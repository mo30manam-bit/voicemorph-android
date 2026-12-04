# VoiceMorph Android
Independent Android app. Package: `com.voicemorph.app`.

## Prototype
- Local microphone monitoring with basic selectable effects.
- Requires microphone permission.
- No root, internet, contacts, SMS, or call-log permission.
- Does not alter audio sent through ordinary cellular calls; standard Android apps cannot replace the cellular-call microphone uplink on non-rooted devices.

## Build
GitHub Actions builds a debug APK on every push to `main` and via manual workflow dispatch. Download the `VoiceMorph-debug` artifact from the Actions run.


## Live audio monitor

VoiceMorph provides two user-selected, visible live-monitor routes: phone microphone to Bluetooth headset, and Bluetooth headset microphone to phone speaker. The microphone service runs only after the user starts it from the foreground app and keeps a persistent notification with a Stop action while active. Bluetooth microphone routing depends on Android device/profile support and must be tested on the target handset.
