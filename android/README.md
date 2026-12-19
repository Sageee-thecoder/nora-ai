# Nora for Android

A hands-off voice assistant for Android. Say the wake word, then speak a task —
Nora listens, talks back, and operates the phone for you: reading the screen,
tapping, swiping, typing, scrolling, and opening apps until the task is done.

Built with Kotlin and Jetpack Compose; targets Android 16 (API 36), minSdk 29.
This is the native sibling of the `Nora AI` web app in this repository (untouched).

## How it works

- **Voice loop** — Gemini Live API over the `BidiGenerateContent` WebSocket,
  defaulting to `gemini-3.1-flash-live-preview` (the lightest non-deprecated
  Flash-class Live model; switchable to `gemini-3.8-live`, `gemini-live-1`,
  `gemini-4-live`, or `gemini-2.5-flash-native-audio-preview-12-2025`).
  Microphone audio streams up at 16 kHz PCM, responses stream back at 24 kHz
  and are played through an `AudioTrack`, with barge-in on interruption. Both
  sides are transcribed live in the app.
- **Wake word** — openWakeWord (Apache-2.0) running fully on-device via ONNX
  Runtime: melspectrogram → speech embedding → wake word model, streamed in
  80 ms chunks. No audio leaves the phone until the wake word fires. Ships with
  the pretrained `Hey Jarvis` and `Alexa` models; pick one in settings.
- **Hands** — an accessibility service executes the model's tool calls:
  `read_screen` (numbered element tree), `tap_element`, `tap_xy`, `swipe`,
  `input_text`, `press` (back/home/recents), `scroll`, `launch_app`,
  `list_apps`, and `look` (a screenshot sent back as a vision frame for
  pixel-level reasoning). Each result flows back as a tool response so the
  model can verify every step.
- **Status** — a draggable floating pill shows wake/active state over any app;
  a foreground-service notification keeps the microphone session alive.

## Build

```bash
./gradlew :app:assembleRelease
```

Release signing expects `app/keystore/nora.jks` (not committed). Create one:

```bash
keytool -genkeypair -keystore app/keystore/nora.jks -alias nora \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass nora123 -keypass nora123 -dname "CN=Nora"
```

Or run `:app:assembleDebug` for a debug APK.

## Setup on the phone

1. Install the APK and open Nora.
2. Paste a Gemini API key ([aistudio.google.com/apikey](https://aistudio.google.com/apikey)).
   It is stored in `EncryptedSharedPreferences` and sent only to Google's API.
3. Grant microphone, notifications, the Nora accessibility service, and
   (optional) "display over other apps".
4. Choose the model and wake word, then **Start listening**.
5. Say the wake word and give it a task, e.g. *"Open Messages and text Sam that
   I'm running late."*

## Notes

- The assistant asks before destructive actions (sending, deleting, paying) and
  never speaks one-time codes or card numbers aloud; this is enforced in its
  system instruction, not technically sandboxed.
- Android restricts background activity starts; the overlay permission both
  enables the status pill and lets Nora launch apps from the background.
- Sessions end automatically after 60 s of silence, returning to wake standby.
