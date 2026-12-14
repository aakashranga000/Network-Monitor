# Network Monitor

Network Monitor is a Kotlin app for Android 12 and newer. It shows the phone’s active connection, distinguishes 5G Standalone (SA) from Non-Standalone (NSA), and lets you set rules for phone internet and hotspot sharing when the connection drops below 5G.

## What you can do

- **Keep phone internet on 5G.** Allow both 5G SA and NSA. Enable **Allow Wi-Fi** to permit Wi-Fi while the rule is active. A Quick Settings tile toggles the rule.
- **Control hotspot sharing below 5G.** Pause the hotspot until 5G returns, or keep it running with separate LTE and slower-network download limits and an optional upload limit. The download limit applies to existing connections.
- **Set your own hotspot credentials.** Save a name and password, show a Wi-Fi join QR code, and copy the proxy address. The app reuses your credentials after a restart.
- **Track changes and usage.** Review the latest 150 connection or rule changes, set a 5G recovery delay, and see how much data the hotspot proxy transferred. An optional daily budget can slow or pause sharing below 5G.

## Run from Android Studio

Open the project in Android Studio with Android SDK 37 installed. Let Gradle sync, select an emulator or a USB-connected Android phone, and click **Run**. Grant Phone permission for cellular detection and Nearby Wi-Fi Devices permission when prompted for hotspot sharing. Android 12 uses Location permission for Wi-Fi Direct.

From PowerShell, build the debug APK and run the unit tests with the Gradle wrapper.

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

On macOS or Linux, use `./gradlew` in place of `.\gradlew.bat`.

## Share mobile data with a laptop

1. Turn on Wi-Fi and turn off Android’s built-in hotspot.
2. Open **Hotspot controls**, choose a policy, and enter a name and password. Tap **Start hotspot**.
3. On the laptop, join the Wi-Fi network shown in the app. The broadcast name starts with `DIRECT-NM-`. You can also scan the join QR code on a compatible device.
4. Set the laptop’s manual HTTP proxy to the gateway and port shown in the app, then open an HTTPS site in the browser.

The app uses a Wi-Fi Direct access point and an HTTPS CONNECT proxy. Client apps need to use the configured proxy. The laptop may show **No Internet** for the Wi-Fi network because the proxy carries the HTTPS traffic over the phone’s mobile data. The daily budget measures proxy payload transferred below 5G and resets at local midnight.

## How the 5G-only rule works

Android asks for VPN consent the first time you enable the rule. The app activates a local VPN when the connection is disallowed and releases it when an allowed connection qualifies. Android’s network reports and carrier NSA reporting can lag a handoff, so traffic may briefly pass during a network change or if the foreground service stops. A recovery delay waits for continuous 5G before reopening access or lifting hotspot limits.

## Testing

Use an emulator to check the interface, permissions, and simulated 5G SA, LTE, and 5G NSA policy changes. The instrumentation runner checks a download across those changes, upload limits, and the Wi-Fi join QR code. With Wi-Fi enabled, pass `-e softap true` to the runner to also check hotspot start, stop, and restart with the chosen credentials. Use a physical 5G phone to verify carrier reporting and handoffs.
