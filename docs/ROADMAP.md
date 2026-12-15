# Roadmap

## 0.1.0 — Diagnostics prototype

- [x] Kotlin + Jetpack Compose project scaffold.
- [x] Active network transport display.
- [x] DNS lookup and IPv4/IPv6 result display.
- [x] HTTPS/TLS connectivity check.
- [x] No telemetry or background network checks.
- [x] GitHub Actions debug APK build.

## 0.2.0 — Local configuration

- [ ] Profile editor.
- [ ] Import and export of versioned JSON settings.
- [ ] Local hostlist editor for organizing diagnostic test targets.
- [ ] Diagnostic history with an explicit clear-history action.

## 0.3.0 — Expanded diagnostics

- [ ] Per-network comparison for Wi-Fi and cellular.
- [ ] DNS response timing across user-selected resolvers.
- [ ] Certificate and TLS protocol reporting using platform APIs.
- [ ] Clear distinction between DNS failure, TLS failure, and general reachability.

## Later

- [ ] Evaluate whether a user-authorized Android VpnService is appropriate for transparent local network diagnostics.
- [ ] Add automated tests before enabling any packet-routing component.
- [ ] Publish signed release APKs only after reproducible release builds and signing are configured.

No milestone should be marked complete until its code is committed and its CI checks pass.
