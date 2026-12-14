# JARVIS Android project — updated backend

The original UI files (`MainActivity.kt` layout and `Views.kt`) are preserved. Open this `Jarvis` folder in Android Studio and sync/build with JDK 17 and Android Gradle Plugin 8.5.2.

## Notes
- Set your Gemini API key in the existing app screen.
- Enable the JARVIS Accessibility Service and grant overlay, microphone, camera (torch), and contacts permissions as needed.
- App discovery uses QUERY_ALL_PACKAGES and package visibility declarations. Google Play distribution is subject to Play's package-visibility policy.
- Android 10+ restricts third-party apps from silently changing Wi-Fi; JARVIS opens the system Wi-Fi panel. Bluetooth similarly opens system settings to let the user confirm.
- Calling opens the dialer with the resolved contact/number; it does not place a call without user confirmation.
- WhatsApp opens a prefilled chat; the user taps Send.
- AI handoff uses Android share intents or package launch. The receiving AI app must be installed and accept the share intent.
- Continuous speech recognition depends on the device's installed speech recognition provider and MIUI battery/background settings.
