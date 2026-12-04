# VoiceMorph Android
Independent Android app. Package: `com.voicemorph.app`.

## Prototype
- Local microphone monitoring with basic selectable effects.
- Requires microphone permission.
- No root, internet, contacts, SMS, or call-log permission.
- Does not alter audio sent through ordinary cellular calls; standard Android apps cannot replace the cellular-call microphone uplink on non-rooted devices.

## Build
GitHub Actions builds a debug APK on every push to `main` and via manual workflow dispatch. Download the `VoiceMorph-debug` artifact from the Actions run.
