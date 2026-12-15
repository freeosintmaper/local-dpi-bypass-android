# Architecture

## Current prototype

The current app is intentionally a diagnostics-only Android application.

- MainActivity: Compose dashboard and user-triggered diagnostics.
- NetworkDiagnostics: reads Android's active network capabilities, uses the OS DNS resolver, and performs a standard HTTPS request.
- Configuration sample: config/default-profile.json.
- No VpnService is declared in the manifest, no TUN device is created, and no device traffic is intercepted.

## Design boundaries

The user interface, diagnostic probes, local configuration, and any future network integration must remain separate modules. The app must never claim that a tunnel or traffic-processing engine is active unless that component is actually running and verified.

## Privacy requirements

- No analytics or telemetry SDK.
- No location, contacts, phone-state, or broad storage permissions.
- Diagnostics run only after an explicit user action.
- Diagnostic output stays on the device.
- Any future network service must clearly disclose what traffic it handles and provide a reliable stop path.

## Future diagnostic integration

Any future VpnService work must be designed for transparent, user-authorized network troubleshooting. It must not silently capture traffic, break the device's connectivity, or claim to provide packet-level controls that Android's public APIs do not expose.
