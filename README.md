# Local DPI Bypass Android

An open-source Android networking project written in Kotlin with Jetpack Compose.

**Current status: diagnostics prototype (v0.1.0).** The current build checks the active network, resolves DNS records through Android's configured resolver, and tests a standard HTTPS/TLS connection to example.com. It does not capture, redirect, rewrite, or evade network traffic. No VPN tunnel is active in this version.

## Goals

- Android app; no root access is required for the diagnostic features.
- No third-party VPN server, account, or subscription.
- No advertising, analytics SDK, or telemetry.
- Diagnostics and configuration are stored locally.
- GPL-3.0 project license.

## What works in this prototype

- Displays whether Android currently reports Wi-Fi, cellular, Ethernet, or another transport.
- Performs DNS resolution for example.com using the device's configured resolver.
- Reports returned IPv4 and IPv6 addresses.
- Performs a normal HTTPS request and reports its result and elapsed time.
- Runs checks only after the user presses the diagnostic button.

The DNS and HTTPS probes contact example.com as an ordinary Internet destination. They are not VPN or proxy servers. No probe results are uploaded by this app.

## Not implemented yet

- No VpnService data plane or TUN packet forwarding.
- No DPI-evasion, packet forgery, traffic rewriting, or segmentation strategies.
- No active per-domain routing or hostlist enforcement.
- No background traffic collection.

The app intentionally does not install a default route or create a tunnel until a complete, tested data plane and clear user-facing controls exist. This avoids silently interrupting the device's Internet connection.

## Build

Requirements: JDK 17, Android SDK Platform 37, Gradle 9.6.0.

From the project root, run:

    gradle --no-daemon assembleDebug

APK output: app/build/outputs/apk/debug/app-debug.apk

GitHub Actions also builds the debug APK on pushes and pull requests to main and uploads it as a workflow artifact.

## Project structure

    app/
      src/main/
        java/org/freeosintmaper/localdpibypass/
          diagnostics/     # DNS, network and HTTPS checks
          ui/              # Compose theme
          MainActivity.kt  # Main screen
        res/values/
      build.gradle.kts
    config/
      default-profile.json
    docs/
      ARCHITECTURE.md
      ROADMAP.md
    .github/workflows/
      android.yml

## Privacy

The app does not request location, contacts, phone, or storage permissions. It has no analytics or crash-reporting SDK. Network diagnostics run only after an explicit user action and use the standard Android network stack.

## License

This project is distributed under the GNU General Public License v3.0. See LICENSE.