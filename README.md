<div align="center">
<img src="docs/banner.png" alt="Skim - voice and screen assistant for Android" width="100%">

# Skim

**The lightweight, open-source Skydive alternative for Android.** Voice, screen guidance and fast AI - on old phones and new ones.

[![Skydive alternative for Android](https://img.shields.io/badge/Skydive-alternative%20for%20Android-5CF2D6?style=flat-square&labelColor=06151B&color=112C38)](#looking-for-skydive-on-android)
[![Android 7.0+](https://img.shields.io/badge/Android-7.0%2B-5CF2D6?style=flat-square&labelColor=06151B&color=112C38)](https://developer.android.com/about/versions)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.x-5CF2D6?style=flat-square&labelColor=06151B&color=112C38)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-5CF2D6?style=flat-square&labelColor=06151B&color=112C38)](https://developer.android.com/compose)
[![Universal APK](https://img.shields.io/badge/ABI-arm%20%7C%20arm64%20%7C%20x86%20%7C%20x86__64-5CF2D6?style=flat-square&labelColor=06151B&color=112C38)](https://developer.android.com/ndk/guides/abis)

[Download APK](https://github.com/junaidaliruk/skim/releases/latest) &nbsp;·&nbsp; [Features](#features) &nbsp;·&nbsp; [Install](#install) &nbsp;·&nbsp; [Build](#build-from-source) &nbsp;·&nbsp; [Privacy](#privacy)

</div>

---

## What is Skim?

Skim is a lightweight, open-source voice assistant and screen guidance app for Android. Talk to it or type a command: it runs common actions offline, reads what is on screen only when you ask, and calls a cloud AI model for the questions that need one.

It is built with Kotlin and Jetpack Compose for phones that do not have flagship hardware - including 32-bit `armv7l` devices on Android 11 with 3 GB of RAM, a big battery, and limited storage. Nothing here assumes a 120 Hz screen or 12 GB of memory.

## Looking for Skydive on Android?

[Skydive](https://openai.com/index/meet-skydive/) is OpenAI's voice-first computer use interface: you speak or type, it sees your screen, and it clicks, types and navigates for you. It lives in the ChatGPT desktop app on macOS and Windows.

There is no Skydive for Android. **Skim is the lightweight, open alternative that runs natively on Android** - including old, cheap and 32-bit phones that other AI apps skip.

| | Skydive | Skim |
|---|---|---|
| **Platform** | macOS / Windows desktop | Android 7.0+ phones and tablets |
| **Input** | Voice and text | Voice and text |
| **Sees your screen** | Yes | Yes, on demand through Accessibility |
| **Can act for you** | Clicks, types, navigates apps | Taps, types, scrolls, navigates apps |
| **Hardware** | A desktop computer | Runs on a 3 GB, 32-bit phone |
| **Works offline** | Cloud AI | Quick commands and device controls do |
| **Source** | Closed | Public |

Skydive is a product of OpenAI. Skim is an independent project and is not affiliated with or endorsed by OpenAI.

## Features

### Voice first
- Push to talk with live speech recognition, or keep the microphone open in the background with voice-activity detection.
- Quick Settings tile, floating companion bubble, and `ACTION_ASSIST` support (long-press Home).
- Spoken replies are optional and off by default.

### Useful without a network
Offline quick commands for the things you do every day: torch, volume, mute, battery and RAM status, storage, device info, opening Wi-Fi/Bluetooth/display/battery/accessibility settings, camera, calculator, browser, timers, and basic navigation (home, back, recents, notifications, quick settings, scroll).

### Screen guidance, on demand
- Optional Accessibility service reads the visible screen only when you trigger it.
- Can tap by text, tap by snapshot id, tap by percentage, type into fields, press enter, scroll and swipe.
- Password fields are masked. Node count and text length are capped so a busy screen cannot blow up memory.

### AI that fits your phone
- Built-in Gemini profiles through Firebase AI Logic: a fast one and a deep one, with an automatic fallback.
- Bring your own key: OpenAI-compatible endpoints, the Gemini API, or Anthropic.
- Per-profile model, base URL, temperature, token limit, timeout, vision support, and custom headers.
- Lite mode, model health checks, and a model picker that can fetch available models from the provider.

### Made for constrained devices
- Compose UI with a bottom bar on phones and a navigation rail on tablets (720dp+).
- Foreground services are typed and scoped; work stops when you stop it.
- Room for history and notes, DataStore for settings, no heavyweight image stack.

## Install

1. Download the APK from [Releases](https://github.com/junaidaliruk/skim/releases/latest).
2. Open it on your phone. Allow "install unknown apps" for your browser or file manager if asked.
3. Launch **Skim** and grant the permissions you want to use.

> The APK is a **debug-signed sideload build** built from this source. It is fine for personal use. If you plan to publish Skim on a store, build and sign it with your own release key.

### Compatibility

| | |
|---|---|
| **Android** | 7.0 (API 24) and newer |
| **Architecture** | Universal APK: `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64` |
| **Download size** | ~17 MB |
| **Tablets / foldables** | Adaptive layout with navigation rail |
| **Verified on** | Infinix HOT 10 Lite (X657B), Android 11, armv7l, 3 GB RAM |

### Permissions

| Permission | Why |
|---|---|
| Microphone | Voice commands and background listening |
| Accessibility service | Read the screen and perform taps/scrolls, only when you ask |
| Display over other apps | The floating Pip companion bubble |
| Notifications | Foreground service status and controls |
| Internet | AI requests and model list fetching |

Everything is optional except what you choose to use. Skim works without the Accessibility service; you just lose screen guidance.

## Build from source

**Requirements:** JDK 21+, Android SDK Platform 37.0, Android Build Tools 37.0.0.

```bash
git clone https://github.com/junaidaliruk/skim.git
cd skim

# Point Gradle at your SDK
echo "sdk.dir=$ANDROID_HOME" > local.properties

# One-time debug keystore (the project's debug config expects ./debug.keystore)
keytool -genkeypair -keystore debug.keystore -storepass android \
  -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 \
  -validity 10000 -dname "CN=Android Debug,O=Android,C=US"

./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

> **Firebase config:** `app/google-services.json` is intentionally not committed. Skim uses Firebase AI Logic for the built-in Gemini profiles - add your own Firebase Android app config to `app/google-services.json` if you want those. The Gradle plugin warns and continues without it, and the custom AI providers (OpenAI-compatible, Gemini API, Anthropic) work with just an API key.

Unit tests (JVM + Robolectric):

```bash
./gradlew testDebugUnitTest
```

## Project structure

```
app/src/main/
├── AndroidManifest.xml
├── java/.../
│   ├── ai/            model profiles, provider clients, API key vault
│   ├── accessibility/ screen reading and action execution
│   ├── agent/         task loop and progress foreground service
│   ├── core/          offline commands, speech, audio, device diagnostics
│   ├── data/          Room database and DataStore settings
│   ├── overlay/       floating Pip bubble
│   ├── quick/         Quick Settings tile
│   ├── ui/            Compose screens, components, theme, view model
│   └── voice/         listening service and voice-activity detection
└── res/               icons, fonts, strings, themes
```

## Tech stack

Kotlin · Jetpack Compose · Material 3 · Coroutines & Flow · Room · DataStore · Firebase AI Logic with App Check · KSP · Gradle & AGP

## Privacy

- Screen text is read only after an explicit trigger. Password fields are masked.
- Nothing is recorded or uploaded in the background.
- AI requests go to the provider you chose (built-in Gemini, or your own endpoint/key).
- Settings and chat history stay on the device. API keys are stored locally in the app's private storage.

## FAQ

**Is there a Skydive alternative for Android?**
Yes - Skim. Skydive is a desktop feature of the ChatGPT app on macOS and Windows. Skim brings voice-driven screen assistance to Android: it listens, reads the screen on demand, and can tap, type, scroll and navigate. It is built to stay lightweight on old and low-end phones, not just flagships.

**Does Skim work on all Android devices?**
It ships as one universal APK for `armeabi-v7a`, `arm64-v8a`, `x86` and `x86_64`, on Android 7.0 and newer. That covers virtually every Android phone or tablet still in use, including old 32-bit devices and 3 GB RAM phones.

**Is Skim lightweight and fast?**
Yes. The APK is about 17 MB, there is no heavy image or ML stack bundled, and the UI is plain Jetpack Compose. It is comfortable on a 3 GB device and does not require a flagship chip.

**Is Skim free?**
Yes. The source is public and installable APKs are published under Releases.

**Does Skim work offline?**
Quick commands and device controls do. AI answers need a network connection.

**Does Skim need root?**
No. Screen guidance uses Android's standard Accessibility service, and the floating bubble uses the overlay permission.

**Which Android versions and devices are supported?**
Android 7.0 (API 24) and newer, on `armeabi-v7a`, `arm64-v8a`, `x86` and `x86_64`. It has been tested on a 32-bit Android 11 phone (Infinix HOT 10 Lite, 3 GB RAM).

**Is Skim a full screen reader?**
No. It is a screen assistant: it reads visible labels and performs actions on demand. It does not replace TalkBack.

**Can I use my own AI provider or API key?**
Yes. Built-in Gemini is optional; you can add OpenAI-compatible, Gemini API, or Anthropic profiles with your own key.

**Where is my data stored?**
On your device. Chat history and settings stay local, and API keys live in the app's private storage.

## Credits

Designed and built by [Junaid Ali](https://github.com/junaidaliruk). The UI uses the Abyssal Reef palette and Jetpack Compose. AI features are powered by Firebase AI Logic (Gemini) and optional third-party providers.

<div align="center">

**Small app. Sharp assistant.**

</div>
