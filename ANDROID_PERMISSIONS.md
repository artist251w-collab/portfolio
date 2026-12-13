# Elder Android app: permission declarations

At the owner's request, `android/lock/src/main/AndroidManifest.xml` declares `RECORD_AUDIO`, `CAMERA`, `READ_SMS`, `READ_CALL_LOG`, `ACCESS_FINE_LOCATION`, `WRITE_SECURE_SETTINGS`, `WRITE_SETTINGS` and `RECEIVE_BOOT_COMPLETED`. Fine location was already declared and is used only through the separately consented Phase 3 flow.

**A manifest entry alone does not grant a permission or implement a feature.** The current `lock` module does not request camera, microphone, SMS or call-log runtime permissions and does not implement recording, camera capture, SMS or call-log reading. It does not add a boot receiver to restart location sharing, nor code to change system settings. Those capabilities are not authorized by this declaration; any future feature needs a clear purpose, conspicuous disclosure, the phone user's separate consent, appropriate OS permissions, stop controls and device/privacy testing. See [PHASE4_LOST_PHONE.md](PHASE4_LOST_PHONE.md) for the features that remain incomplete. Other modules in this repository are separate prototypes with different capabilities.

- Camera and microphone require Android runtime permission. The camera and microphone hardware features are marked optional so these unused declarations do not intentionally exclude devices without that hardware.
- SMS and call-log access are sensitive and heavily restricted by Google Play policies. Adding these declarations without an allowed, necessary purpose may prevent Play distribution. Remove unused permissions before release and review the current Play policies.
- `WRITE_SECURE_SETTINGS` is a protected/privileged permission and is not granted to a regular app merely because it is in the manifest; device-owner status alone does not grant it. The app must not assume it works or bypass platform security. Android lint may flag this declaration.
- `WRITE_SETTINGS` is special app access requiring separate OS approval where applicable; no settings-writing flow is provided.
- `RECEIVE_BOOT_COMPLETED` does not itself create a receiver or restart location. Existing AndroidX WorkManager may have its own library-provided boot handling, but the separately consented location foreground service is not designed to automatically restart after reboot.

These declarations do not alter the Phase 1 Device Owner removal protection, the Phase 2 remote-assistance policy, or the Phase 3 location-consent flow. Security rules, builds with a real Firebase project, and physical-device behavior still require testing.
