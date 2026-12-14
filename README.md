# Lakra AI

Lakra AI is a native Android short-video creator. Enter a topic or script to generate a scene-by-scene script and scene images, create a device-local voiceover with Android Text-to-Speech, then render and save an MP4 with scene subtitles.

## Setup

1. Open **Settings** in the app and add a Gemini API key for script generation. If no Gemini key is set, the app uses Pollinations.ai's public text endpoint.
2. Add an optional Pollinations.ai API key for script and image requests.
3. Enter a topic or script, generate the scenes, then choose **Export & Save MP4** and a destination on your device.

API keys are stored in the app's local preferences. Requests go directly from the device to the selected provider over HTTPS. Provider pricing, availability, free tiers, usage limits and terms are controlled by those providers; the app cannot promise unlimited free generation. Voiceover uses the Android TTS engine and does not require an external voice API.

Video encoding uses Android `MediaCodec` and MP4 muxing uses `MediaMuxer`; no FFmpeg binary or server is required. The exported video is rendered locally and includes the generated scene images, narration subtitles and TTS voiceover.

## Build

Build the debug APK with:

```sh
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.