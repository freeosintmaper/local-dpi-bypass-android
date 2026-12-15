#include <jni.h>

#include <arpa/inet.h>
#include <cerrno>
#include <cctype>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <netdb.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <vector>

namespace {

JavaVM* g_vm = nullptr;
jobject g_vpn_service = nullptr;

std::atomic<bool> g_running{false};
std::atomic<int> g_listener_fd{-1};
std::mutex g_lifecycle_mutex;
std::mutex g_state_mutex;
std::condition_variable g_workers_cv;
std::set<int> g_active_fds;
std::set<std::string> g_target_hosts;
std::string g_username;
std::string g_password;
int g_split_offset = 0;
int g_workers = 0;
std::thread g_accept_thread;

constexpr int kMaxTlsRecordSize = 18432;
constexpr int kConnectTimeoutMs = 10000;

void track_fd(int fd) {
    if (fd < 0) return;
    std::lock_guard<std::mutex> lock(g_state_mutex);
    g_active_fds.insert(fd);
}

void close_tracked_fd(int fd) {
    if (fd < 0) return;
    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        g_active_fds.erase(fd);
    }
    shutdown(fd, SHUT_RDWR);
    close(fd);
}

void worker_finished() {
    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        if (g_workers > 0) --g_workers;
    }
    g_workers_cv.notify_all();
}

bool read_exact(int fd, void* output, size_t length) {
    auto* out = static_cast<uint8_t*>(output);
    size_t received = 0;
    while (received < length) {
        const ssize_t count = recv(fd, out + received, length - received, 0);
        if (count == 0) return false;
        if (count < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        received += static_cast<size_t>(count);
    }
    return true;
}

bool send_all(int fd, const uint8_t* data, size_t length) {
    size_t sent = 0;
    while (sent < length) {
        const ssize_t count = send(fd, data + sent, length - sent, MSG_NOSIGNAL);
        if (count < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        if (count == 0) return false;
        sent += static_cast<size_t>(count);
    }
    return true;
}

bool protect_socket(int fd) {
    if (g_vm == nullptr || g_vpn_service == nullptr) return false;

    JNIEnv* env = nullptr;
    bool attached = false;
    const jint state = g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (state == JNI_EDETACHED) {
        if (g_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return false;
        attached = true;
    } else if (state != JNI_OK) {
        return false;
    }

    bool protected_socket = false;
    jobject service_local = env->NewLocalRef(g_vpn_service);
    if (service_local != nullptr) {
        jclass service_class = env->GetObjectClass(service_local);
        if (service_class != nullptr) {
            const jmethodID protect_method =
                env->GetMethodID(service_class, "protect", "(I)Z");
            if (protect_method != nullptr) {
                protected_socket =
                    env->CallBooleanMethod(service_local, protect_method, fd) == JNI_TRUE;
            }
            env->DeleteLocalRef(service_class);
        }
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            protected_socket = false;
        }
        env->DeleteLocalRef(service_local);
    }

    if (attached) g_vm->DetachCurrentThread();
    return protected_socket;
}

std::string lowercase(std::string value) {
    std::transform(value.begin(), value.end(), value.begin(),
                   [](unsigned char ch) { return static_cast<char>(std::tolower(ch)); });
    return value;
}

bool host_matches_targets(const std::string& raw_host) {
    const std::string host = lowercase(raw_host);
    std::lock_guard<std::mutex> lock(g_state_mutex);

    for (const auto& target : g_target_hosts) {
        if (host == target) return true;
        if (host.size() > target.size() &&
            host.compare(host.size() - target.size(), target.size(), target) == 0 &&
            host[host.size() - target.size() - 1] == '.') {
            return true;
        }
    }
    return false;
}

uint16_t read_u16(const uint8_t* data) {
    return static_cast<uint16_t>((static_cast<uint16_t>(data[0]) << 8) | data[1]);
}

uint32_t read_u24(const uint8_t* data) {
    return (static_cast<uint32_t>(data[0]) << 16) |
           (static_cast<uint32_t>(data[1]) << 8) |
           static_cast<uint32_t>(data[2]);
}

/*
 * Reads the SNI host_name from a complete, first TLS handshake record.
 * The parser bounds-checks every length and returns an empty string for
 * non-TLS data, malformed ClientHello messages, ECH-only names, or a
 * ClientHello split across multiple TLS records.
 */
std::string parse_client_hello_sni(const std::vector<uint8_t>& record) {
    if (record.size() < 9 || record[0] != 0x16 || record[1] != 0x03) return {};
    const size_t record_length = read_u16(record.data() + 3);
    if (record_length + 5 != record.size()) return {};

    size_t pos = 5;
    const size_t record_end = record.size();
    if (pos + 4 > record_end || record[pos] != 0x01) return {};

    const uint32_t handshake_length = read_u24(record.data() + pos + 1);
    pos += 4;
    if (handshake_length > record_end - pos) return {};
    const size_t hello_end = pos + handshake_length;

    if (pos + 2 + 32 > hello_end) return {};
    pos += 2 + 32;

    if (pos + 1 > hello_end) return {};
    const size_t session_id_length = record[pos++];
    if (session_id_length > hello_end - pos) return {};
    pos += session_id_length;

    if (pos + 2 > hello_end) return {};
    const size_t cipher_length = read_u16(record.data() + pos);
    pos += 2;
    if (cipher_length > hello_end - pos) return {};
    pos += cipher_length;

    if (pos + 1 > hello_end) return {};
    const size_t compression_length = record[pos++];
    if (compression_length > hello_end - pos) return {};
    pos += compression_length;

    if (pos == hello_end) return {};
    if (pos + 2 > hello_end) return {};
    const size_t extensions_length = read_u16(record.data() + pos);
    pos += 2;
    if (extensions_length > hello_end - pos) return {};
    const size_t extensions_end = pos + extensions_length;

    while (pos + 4 <= extensions_end) {
        const uint16_t extension_type = read_u16(record.data() + pos);
        const size_t extension_length = read_u16(record.data() + pos + 2);
        pos += 4;
        if (extension_length > extensions_end - pos) return {};

        if (extension_type == 0x0000 && extension_length >= 5) {
            const size_t list_length = read_u16(record.data() + pos);
            size_t name_pos = pos + 2;
            const size_t name_end = std::min(pos + extension_length, name_pos + list_length);

            while (name_pos + 3 <= name_end) {
                const uint8_t name_type = record[name_pos++];
                const size_t name_length = read_u16(record.data() + name_pos);
                name_pos += 2;
                if (name_length > name_end - name_pos) return {};

                if (name_type == 0 && name_length > 0) {
                    return lowercase(std::string(
                        reinterpret_cast<const char*>(record.data() + name_pos),
                        name_length));
                }
                name_pos += name_length;
            }
        }

        pos += extension_length;
    }

    return {};
}

bool send_socks_reply(int client_fd, uint8_t reply_code) {
    const uint8_t reply[10] = {
        0x05, reply_code, 0x00, 0x01,
        0x00, 0x00, 0x00, 0x00,
        0x00, 0x00
    };
    return send_all(client_fd, reply, sizeof(reply));
}

bool authenticate_socks_client(int client_fd) {
    uint8_t header[2];
    if (!read_exact(client_fd, header, sizeof(header)) || header[0] != 0x05) return false;

    const size_t method_count = header[1];
    if (method_count == 0) return false;

    std::vector<uint8_t> methods(method_count);
    if (!read_exact(client_fd, methods.data(), methods.size())) return false;

    const bool require_auth = !g_username.empty() || !g_password.empty();
    const uint8_t required_method = require_auth ? 0x02 : 0x00;
    if (std::find(methods.begin(), methods.end(), required_method) == methods.end()) {
        const uint8_t reject[2] = {0x05, 0xff};
        send_all(client_fd, reject, sizeof(reject));
        return false;
    }

    const uint8_t selection[2] = {0x05, required_method};
    if (!send_all(client_fd, selection, sizeof(selection))) return false;
    if (!require_auth) return true;

    uint8_t auth_header[2];
    if (!read_exact(client_fd, auth_header, sizeof(auth_header)) || auth_header[0] != 0x01) {
        return false;
    }

    std::string username(auth_header[1], '\0');
    if (!read_exact(client_fd, username.data(), username.size())) return false;

    uint8_t password_length = 0;
    if (!read_exact(client_fd, &password_length, 1)) return false;
    std::string password(password_length, '\0');
    if (!read_exact(client_fd, password.data(), password.size())) return false;

    const bool accepted = username == g_username && password == g_password;
    const uint8_t auth_reply[2] = {0x01, static_cast<uint8_t>(accepted ? 0x00 : 0x01)};
    send_all(client_fd, auth_reply, sizeof(auth_reply));
    return accepted;
}

int connect_protected_socket(const std::string& host, uint16_t port) {
    struct addrinfo hints {};
    hints.ai_family = AF_UNSPEC;
    hints.ai_socktype = SOCK_STREAM;
    hints.ai_protocol = IPPROTO_TCP;

    char service[8];
    snprintf(service, sizeof(service), "%u", static_cast<unsigned int>(port));

    struct addrinfo* addresses = nullptr;
    if (getaddrinfo(host.c_str(), service, &hints, &addresses) != 0) return -1;

    int connected_fd = -1;
    for (struct addrinfo* item = addresses; item != nullptr; item = item->ai_next) {
        if (!g_running.load()) break;

        const int fd = socket(item->ai_family, item->ai_socktype, item->ai_protocol);
        if (fd < 0) continue;
        track_fd(fd);

        int no_delay = 1;
        setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &no_delay, sizeof(no_delay));

        if (!protect_socket(fd)) {
            close_tracked_fd(fd);
            continue;
        }

        const int original_flags = fcntl(fd, F_GETFL, 0);
        if (original_flags < 0 || fcntl(fd, F_SETFL, original_flags | O_NONBLOCK) < 0) {
            close_tracked_fd(fd);
            continue;
        }

        int result = connect(fd, item->ai_addr, item->ai_addrlen);
        if (result < 0 && errno == EINPROGRESS) {
            struct pollfd poll_fd {};
            poll_fd.fd = fd;
            poll_fd.events = POLLOUT;
            result = poll(&poll_fd, 1, kConnectTimeoutMs);
            if (result > 0) {
                int socket_error = 0;
                socklen_t error_length = sizeof(socket_error);
                if (getsockopt(fd, SOL_SOCKET, SO_ERROR, &socket_error, &error_length) < 0 ||
                    socket_error != 0) {
                    result = -1;
                } else {
                    result = 0;
                }
            } else {
                result = -1;
            }
        }

        if (fcntl(fd, F_SETFL, original_flags) < 0) result = -1;
        if (result == 0) {
            connected_fd = fd;
            break;
        }
        close_tracked_fd(fd);
    }

    freeaddrinfo(addresses);
    return connected_fd;
}

bool read_and_forward_first_payload(int client_fd, int remote_fd) {
    uint8_t header[5];
    if (!read_exact(client_fd, header, sizeof(header))) return false;

    std::vector<uint8_t> first_record(header, header + sizeof(header));
    const bool looks_like_tls = header[0] == 0x16 && header[1] == 0x03;

    if (looks_like_tls) {
        const size_t payload_length = read_u16(header + 3);
        if (payload_length == 0 || payload_length > kMaxTlsRecordSize) {
            return send_all(remote_fd, first_record.data(), first_record.size());
        }

        first_record.resize(5 + payload_length);
        if (!read_exact(client_fd, first_record.data() + 5, payload_length)) return false;

        const std::string sni = parse_client_hello_sni(first_record);
        int split_offset = 0;
        {
            std::lock_guard<std::mutex> lock(g_state_mutex);
            split_offset = g_split_offset;
        }

        if (!sni.empty() && split_offset > 0 &&
            static_cast<size_t>(split_offset) < first_record.size() &&
            host_matches_targets(sni)) {
            int no_delay = 1;
            setsockopt(remote_fd, IPPROTO_TCP, TCP_NODELAY, &no_delay, sizeof(no_delay));

            const size_t split = static_cast<size_t>(split_offset);
            return send_all(remote_fd, first_record.data(), split) &&
                   send_all(remote_fd, first_record.data() + split,
                            first_record.size() - split);
        }
    }

    return send_all(remote_fd, first_record.data(), first_record.size());
}

void relay_bidirectional(int client_fd, int remote_fd) {
    uint8_t buffer[16 * 1024];
    struct pollfd descriptors[2] = {
        {client_fd, POLLIN, 0},
        {remote_fd, POLLIN, 0}
    };

    while (g_running.load()) {
        const int ready = poll(descriptors, 2, 1000);
        if (ready < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (ready == 0) continue;

        bool should_stop = false;
        for (int i = 0; i < 2; ++i) {
            if (descriptors[i].revents & (POLLERR | POLLHUP | POLLNVAL)) {
                should_stop = true;
                break;
            }
            if (descriptors[i].revents & POLLIN) {
                const ssize_t count = recv(descriptors[i].fd, buffer, sizeof(buffer), 0);
                if (count <= 0) {
                    should_stop = true;
                    break;
                }
                const int destination = descriptors[1 - i].fd;
                if (!send_all(destination, buffer, static_cast<size_t>(count))) {
                    should_stop = true;
                    break;
                }
            }
        }
        if (should_stop) break;
    }
}

bool read_socks_destination(int client_fd, std::string& host, uint16_t& port,
                            uint8_t& command) {
    uint8_t request_header[4];
    if (!read_exact(client_fd, request_header, sizeof(request_header))) return false;
    if (request_header[0] != 0x05 || request_header[2] != 0x00) return false;

    command = request_header[1];
    const uint8_t address_type = request_header[3];

    if (address_type == 0x01) {
        uint8_t address[4];
        if (!read_exact(client_fd, address, sizeof(address))) return false;
        char text[INET_ADDRSTRLEN] = {};
        if (inet_ntop(AF_INET, address, text, sizeof(text)) == nullptr) return false;
        host = text;
    } else if (address_type == 0x04) {
        uint8_t address[16];
        if (!read_exact(client_fd, address, sizeof(address))) return false;
        char text[INET6_ADDRSTRLEN] = {};
        if (inet_ntop(AF_INET6, address, text, sizeof(text)) == nullptr) return false;
        host = text;
    } else if (address_type == 0x03) {
        uint8_t length = 0;
        if (!read_exact(client_fd, &length, 1) || length == 0) return false;
        host.resize(length);
        if (!read_exact(client_fd, host.data(), host.size())) return false;
    } else {
        return false;
    }

    uint8_t port_bytes[2];
    if (!read_exact(client_fd, port_bytes, sizeof(port_bytes))) return false;
    port = read_u16(port_bytes);
    return true;
}

void handle_client(int client_fd) {
    int remote_fd = -1;

    timeval timeout {};
    timeout.tv_sec = 30;
    setsockopt(client_fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout));

    if (!authenticate_socks_client(client_fd)) {
        close_tracked_fd(client_fd);
        return;
    }

    std::string host;
    uint16_t port = 0;
    uint8_t command = 0;
    if (!read_socks_destination(client_fd, host, port, command)) {
        close_tracked_fd(client_fd);
        return;
    }

    // TCP CONNECT is supported in this release. UDP ASSOCIATE and BIND are
    // rejected explicitly rather than being silently misrepresented as working.
    if (command != 0x01) {
        send_socks_reply(client_fd, 0x07);
        close_tracked_fd(client_fd);
        return;
    }

    remote_fd = connect_protected_socket(host, port);
    if (remote_fd < 0) {
        send_socks_reply(client_fd, 0x05);
        close_tracked_fd(client_fd);
        return;
    }

    if (!send_socks_reply(client_fd, 0x00)) {
        close_tracked_fd(remote_fd);
        close_tracked_fd(client_fd);
        return;
    }

    timeval no_timeout {};
    setsockopt(client_fd, SOL_SOCKET, SO_RCVTIMEO, &no_timeout, sizeof(no_timeout));

    if (read_and_forward_first_payload(client_fd, remote_fd)) {
        relay_bidirectional(client_fd, remote_fd);
    }

    close_tracked_fd(remote_fd);
    close_tracked_fd(client_fd);
}

void accept_loop() {
    while (g_running.load()) {
        const int listener = g_listener_fd.load();
        if (listener < 0) break;

        sockaddr_storage client_address {};
        socklen_t address_length = sizeof(client_address);
        const int client_fd = accept(listener,
                                     reinterpret_cast<sockaddr*>(&client_address),
                                     &address_length);
        if (client_fd < 0) {
            if (errno == EINTR) continue;
            if (!g_running.load()) break;
            continue;
        }

        {
            std::lock_guard<std::mutex> lock(g_state_mutex);
            if (!g_running.load()) {
                close(client_fd);
                break;
            }
            g_active_fds.insert(client_fd);
            ++g_workers;
        }

        try {
            std::thread([client_fd]() {
                handle_client(client_fd);
                worker_finished();
            }).detach();
        } catch (...) {
            close_tracked_fd(client_fd);
            worker_finished();
        }
    }
}

bool start_server(JNIEnv* env, jobject vpn_service, int port, int split_offset,
                  const std::set<std::string>& targets,
                  const std::string& username, const std::string& password) {
    std::lock_guard<std::mutex> lifecycle_lock(g_lifecycle_mutex);
    if (g_running.load()) return false;
    if (vpn_service == nullptr || port < 1 || port > 65535) return false;

    sockaddr_in address {};
    address.sin_family = AF_INET;
    address.sin_port = htons(static_cast<uint16_t>(port));
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);

    const int listener = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (listener < 0) return false;

    int reuse = 1;
    setsockopt(listener, SOL_SOCKET, SO_REUSEADDR, &reuse, sizeof(reuse));

    if (bind(listener, reinterpret_cast<sockaddr*>(&address), sizeof(address)) < 0 ||
        listen(listener, 128) < 0) {
        close(listener);
        return false;
    }

    g_vpn_service = env->NewGlobalRef(vpn_service);
    if (g_vpn_service == nullptr) {
        close(listener);
        return false;
    }

    {
        std::lock_guard<std::mutex> state_lock(g_state_mutex);
        g_target_hosts = targets;
        g_username = username;
        g_password = password;
        g_split_offset = std::max(0, std::min(split_offset, 16384));
        g_active_fds.clear();
        g_workers = 0;
    }

    g_listener_fd.store(listener);
    g_running.store(true);

    try {
        g_accept_thread = std::thread(accept_loop);
    } catch (...) {
        g_running.store(false);
        g_listener_fd.store(-1);
        shutdown(listener, SHUT_RDWR);
        close(listener);
        env->DeleteGlobalRef(g_vpn_service);
        g_vpn_service = nullptr;
        return false;
    }

    return true;
}

void stop_server(JNIEnv* env) {
    std::lock_guard<std::mutex> lifecycle_lock(g_lifecycle_mutex);
    if (!g_running.exchange(false)) {
        if (g_vpn_service != nullptr) {
            env->DeleteGlobalRef(g_vpn_service);
            g_vpn_service = nullptr;
        }
        return;
    }

    const int listener = g_listener_fd.exchange(-1);
    if (listener >= 0) {
        shutdown(listener, SHUT_RDWR);
        close(listener);
    }

    if (g_accept_thread.joinable()) g_accept_thread.join();

    {
        std::lock_guard<std::mutex> state_lock(g_state_mutex);
        for (const int fd : g_active_fds) shutdown(fd, SHUT_RDWR);
    }

    {
        std::unique_lock<std::mutex> state_lock(g_state_mutex);
        g_workers_cv.wait(state_lock, [] { return g_workers == 0; });
        g_target_hosts.clear();
        g_username.clear();
        g_password.clear();
        g_split_offset = 0;
        g_active_fds.clear();
    }

    if (g_vpn_service != nullptr) {
        env->DeleteGlobalRef(g_vpn_service);
        g_vpn_service = nullptr;
    }
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_vm = vm;
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_freeosintmaper_localdpibypass_network_NativeSocksProxy_nativeStart(
    JNIEnv* env, jobject, jobject vpn_service, jint port, jint split_offset,
    jobjectArray target_hosts, jstring username, jstring password) {
    std::set<std::string> targets;

    const jsize count = target_hosts == nullptr ? 0 : env->GetArrayLength(target_hosts);
    for (jsize index = 0; index < count; ++index) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(target_hosts, index));
        if (item == nullptr) continue;
        const char* text = env->GetStringUTFChars(item, nullptr);
        if (text != nullptr) {
            std::string host = lowercase(text);
            while (!host.empty() && host.front() == '.') host.erase(host.begin());
            while (!host.empty() && host.back() == '.') host.pop_back();
            if (host.rfind("*.", 0) == 0) host.erase(0, 2);
            if (!host.empty()) targets.insert(host);
            env->ReleaseStringUTFChars(item, text);
        }
        env->DeleteLocalRef(item);
    }

    const char* user_text = username == nullptr ? nullptr : env->GetStringUTFChars(username, nullptr);
    const char* pass_text = password == nullptr ? nullptr : env->GetStringUTFChars(password, nullptr);
    const std::string user = user_text == nullptr ? "" : user_text;
    const std::string pass = pass_text == nullptr ? "" : pass_text;

    const bool result = start_server(env, vpn_service, port, split_offset,
                                     targets, user, pass);

    if (user_text != nullptr) env->ReleaseStringUTFChars(username, user_text);
    if (pass_text != nullptr) env->ReleaseStringUTFChars(password, pass_text);

    return result ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_freeosintmaper_localdpibypass_network_NativeSocksProxy_nativeStop(
    JNIEnv* env, jobject) {
    stop_server(env);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_freeosintmaper_localdpibypass_network_NativeSocksProxy_nativeIsRunning(
    JNIEnv*, jobject) {
    return g_running.load() ? JNI_TRUE : JNI_FALSE;
}
