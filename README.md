# VoiceMorph Android

A standalone Android app for three independent, user-selected live audio routes.

## Required audio modes

1. **Phone mic → Bluetooth headset** — captures from the phone's built-in microphone and plays to the headset's A2DP/LE media output. It deliberately does not enable Bluetooth SCO or communication mode, because those global communication routes can select the headset microphone instead.
2. **Bluetooth headset mic → phone speaker** — uses the headset's HFP/SCO or LE communication microphone and plays through the phone speaker.
3. **Full-duplex intercom** — runs two independent paths simultaneously: phone mic → headset and headset mic → phone speaker. No push-to-talk button is required.

The app checks actual Android-routed devices before declaring a mode active. Android device audio policy can prohibit simultaneous capture from the built-in microphone and Bluetooth headset microphone; if the phone refuses either route, VoiceMorph reports the exact failure rather than pretending that full duplex is working.

## Background and controls

- Audio runs in a user-started microphone foreground service with an ongoing notification.
- Swiping the app task away does not intentionally stop the foreground service. Use the notification's Pause/Resume, WAV Recording, or Stop controls.
- A partial wake lock is held only while the live audio service is active.
- Android's microphone privacy indicator remains visible while capture is active.
- Media-button gestures are best-effort: single tap pauses/resumes, double tap toggles WAV recording, and a long press after the two-tap sequence cycles modes. The Soundcore firmware must emit compatible media-button events; this cannot be guaranteed for every earbud touch configuration.
- WAV files are saved in the app-specific directory: `Android/data/com.voicemorph.app/files/VoiceMorph/Recordings`.

## Device and Android limitations

- Bluetooth headset microphone use requires an available HFP/SCO or LE communication route.
- Mode 1 requires a Bluetooth A2DP or LE playback route.
- Mode 3 depends on the handset audio HAL and policy allowing two simultaneous microphone inputs and two independent outputs. This must be validated on the target handset and headset; a successful APK build does not prove hardware compatibility.
- The app cannot intercept or replace audio in ordinary cellular calls on a non-rooted Android device.
- The app is separate from other projects and has package ID `com.voicemorph.app`.

## Build and verification

GitHub Actions builds a debug APK on pushes to `main`. Build output is a compile/package check only. Physical testing on the target Samsung handset and Soundcore R50i NC is required for final acceptance.
