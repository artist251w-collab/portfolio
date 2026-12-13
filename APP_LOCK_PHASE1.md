# Family Helper — Phase 1 Device Owner app lock

This is a **separate, consent-led prototype**, not an update to the earlier screen-sharing Helper or the earlier Family Phone Guard kiosk. It consists of two Android/Kotlin/Compose modules:

```text
android/lock/                 elder Device Owner / managed home app
android/owner/                Android owner dashboard and QR generator
backend/functions/src/        pairing, push notifications and policy wake-up
firestore.rules               family membership, app-lock policy/status/request rules
```

**Scope update:** The original Phase 1 design did not request location. The current `android/lock` module also includes the separately consented [Phase 3 location/SOS prototype](LOCATION_SOS_PHASE3.md), which declares and may request location permissions; do not use this current build if a location-free app is required. At the owner's explicit request, the manifest also declares camera, microphone, SMS, call-log, settings-write and boot permissions. This module does not request those dangerous permissions at runtime or implement camera/microphone capture, SMS/call-log access, settings writing or an automatic location restart. Declaring a permission does not grant it or add a feature. It does not declare screen-capture or accessibility access. The approved Camera app is a separate app the phone user can choose to open. The older prototypes remain in the repository and have different capabilities.

> **Prototype, not a verified security product.** Both Android apps have compiled in GitHub Actions using non-working Firebase placeholders, but neither app nor QR enrollment has been run on a device, and Firestore rules have not been tested in an emulator. Device Owner provisioning and kiosk escapes vary significantly by Android release, vendor and installed app. Do not deploy on a family member's daily phone until you have a physical test device, informed consent, a recovery plan, successful end-to-end tests and an independent security review.

## Implemented behavior

- Android 12+ fully managed-device provisioning through the owner's private QR. Android's setup wizard installs the signed DPC as Device Owner, then opens a visible consent/pairing screen. A consented user sees who manages the device and must tap **I understand — pair and continue**. The app waits for an approved family, a decryptable PIN policy, and notification permission before it enters its managed home screen. The policy restrictions are not applied until setup is completed.
- The owner Android app signs in with Firebase email/password, lists the owner's family records and last reported protection state, and creates a family with a one-time pairing code and a locally generated family key. It generates the provisioning QR using a supplied signed APK HTTPS URL and checksum.
- The owner can select the default Phone, WhatsApp, YouTube, Camera, Gallery and Messages entries and add package names. Phone is intentionally mandatory for safety. Device-specific default handlers are resolved on the elder device; unavailable or ambiguous handlers can be omitted. The managed home app is always allowed. Settings, Play Store, installer packages, the system resolver and detected home/app-drawer activities are excluded from the allowlist, even if added by package name.
- Device Owner applies Lock Task mode and install/uninstall restrictions. It enables the Lock Task notification and home features, displays a `Protected by Family Helper` ongoing notification, and provides **Request change** from the visible home screen. Notification tap opens that screen and displays the manager name. Android itself ultimately controls notification visibility and whether a notification can be dismissed; this is not a guarantee that the notification is always visible or non-removable on every device.
- Owner options require a six-digit PIN. Three consecutive wrong six-digit entries trigger a 60-second cooldown persisted on the phone and a best-effort Firebase owner alert. A successful PIN opens **maintenance mode**, where Settings, the installed Play Store and available device launchers/app drawer can be opened and install/uninstall restrictions are cleared. Tap **Re-enable protection** on the managed home screen when finished. Maintenance does **not** automatically expire: until protection is re-enabled, installs and removals are allowed. The Device Owner app itself remains uninstall-blocked; removing management generally requires a factory reset.
- **Request change** creates a Firestore request and sends a best-effort push to the owner. The owner may approve or deny it; the decision appears on the elder phone. Approval is an informational response, **not** a PIN bypass or automatic policy change.
- Policy/PIN changes are written to Firestore. An FCM wake and a periodic WorkManager sync attempt to apply them. Until the device receives and applies a change, it continues using the last valid local policy and PIN. Reported lock state is a last check-in, not proof of present device state; the owner list shows it as stale after 30 minutes.

## Security and platform limitations

1. **The phone is fully managed.** Device Owner can control sensitive device policies. The elder's agreement must be obtained before resetting or enrolling their phone. Android sets Device Owner **before** launching the app's final consent screen; if the user declines at that point, stop and factory reset to remove management. Do not represent the device as unmanaged simply because in-app consent was declined.
2. **Kiosk is not universal containment.** Lock Task blocks launching non-allowlisted packages under Android's rules, not every function or deep link inside an allowed package. OEM settings components, dialers, app choosers, device-admin screens and vendor launchers can differ. Notification access requires Lock Task HOME and NOTIFICATIONS features, which expose some system UI. Test that Settings, installation, app drawer, notification shortcuts, sharing intents, recents and every allowed app cannot escape without a PIN on your exact device. Do not rely on this prototype if any test fails. A reset/recovery mode, ADB/root or physical compromise may bypass management.
3. **The PIN is not a strong secret against an attacker with the phone or private QR.** The PIN is PBKDF2-HMAC-SHA256 hashed with a random salt on the owner device; the verifier is AES-GCM encrypted before Firestore upload, using the locally held family key in the QR. The elder stores the key/verifier in Android Keystore-backed encrypted preferences. A six-digit PIN has only one million possibilities. The app's cooldown is local, uses the device wall clock, and is not tamper-proof or a substitute for an OS hardware-backed rate limit. A project administrator cannot read the PIN verifier from ciphertext alone without the family key, but Firestore/project administrators can change app policies and metadata; this is not an audited end-to-end security system.
4. **The QR is a credential.** It includes the one-time family code and the private family key. Anyone who copies it may race the intended phone to pair, and anyone with the key and encrypted verifier can attempt offline PIN guessing. Display/scan in person, do not publish or use online QR decoders, avoid screenshots, and generate a new QR if exposed. Codes expire in 15 minutes and are single-use. Firebase rules authorize one elder UID per family. A failed setup retry by the *same* already-paired anonymous UID is allowed so network interruptions do not orphan an enrollment.
5. The owner family key is stored only in encrypted app preferences on the owner phone and in the private QR/elder phone; there is **no key recovery, device revocation or re-pair UI**. Losing the owner app data/device or the elder anonymous Firebase identity can require a new family and device reset. The code can show sensitive provisioning details alongside the QR for in-person setup; protect them as carefully as the QR. Do not deploy without a tested recovery plan.
6. FCM, Firestore, local clock, Android power management and OEM restrictions can delay or lose push notifications and policy updates. A notification/channel can be disabled by the OS/user; `setOngoing` does not provide an absolute non-removability guarantee. Android may suppress or delay background sync. Test emergency calling and recovery on your actual configuration. Do not depend on this system for emergency access.
7. Firebase provides TLS and Google-managed encryption at rest; app lists, pairing metadata, manager name, request decisions, status and event text are not end-to-end encrypted. Keep the Firebase project private, enforce MFA, review rules and billing, implement retention/deletion, and have a security/privacy review before using real personal data. No advertising or analytics SDK was intentionally added.

## Prerequisites and Firebase setup

- A **dedicated Android 12+ test phone** supporting Android Enterprise fully managed-device QR provisioning, with an internet connection during setup. Factory reset erases data. Do not start with an existing daily-use phone or one controlled by another organization.
- A separate Android 9+ owner phone; Android Studio, JDK 17 and Android SDK 35; a Firebase project on a plan supporting Cloud Functions and Scheduler; Node.js 20 and Firebase CLI. QR installation requires a reachable public **HTTPS** URL serving the exact signed elder APK, without an interactive login. Use stable hosting you control.
- In Firebase enable **Email/Password** and **Anonymous** Authentication; create the default Firestore database in production mode. The existing functions use `us-central1`. Register **two Android apps** in the same Firebase project:
  - `com.familyhelper.lock`: download its `google-services.json` to `android/lock/google-services.json`.
  - `com.familyhelper.owner`: download its separate `google-services.json` to `android/owner/google-services.json`.
  Both configuration files are intentionally ignored by Git. No Firebase service-account key belongs in either APK. The original modules have separate application IDs/config files.
- Deploy the updated functions and rules from the repository root:

  ```sh
  firebase login
  firebase use --add
  cd backend/functions
  npm ci
  npm run build
  cd ../..
  firebase deploy --only firestore:rules,firestore:indexes,functions
  ```

  Enable requested Google Cloud APIs. `notifyLockRequest` and `notifyEvent` deliver owner alerts; `wakeLockPolicy` sends a data message to the managed device on policy change. Both apps require working Firebase Auth/Firestore and Google Play services. Deploying may incur charges. Firebase Security Rules must be independently tested with the Emulator Suite before production.

## Build and install the owner app

1. After placing `android/owner/google-services.json`, open `android/` in Android Studio and run the `owner` configuration on the owner phone, or:

   ```sh
   cd android
   ./gradlew :owner:assembleDebug
   adb install -r owner/build/outputs/apk/debug/owner-debug.apk
   ```

2. Allow owner notifications on Android 13+. Sign in or create an email/password account. Tap **Create a family phone**. Use a distinct family for each elder device; the backend allows one elder UID per family. Select the family, choose apps and enter/confirm a six-digit PIN. Save the policy before provisioning. The owner app generates the family key on this owner installation.
3. Keep the owner phone secure. Status is based on check-ins; the first value may say not paired until the elder phone completes setup. The app refreshes the owner's FCM token via WorkManager, but push delivery is not guaranteed. The backend stores one owner push token per family, so signing in from another owner app/device can replace the earlier token.

## Choosing installed apps (owner catalog)

The owner app now offers **Choose from installed apps** in addition to the six built-in entries. The phone publishes up to 60 ordinary launchable apps (package, display label) to `appCatalog/current`; the owner selects from that list and saves the policy, which is capped at 60 approved entries.

- This is a convenience list, not an expansion of privileges. The same `safePackage` filter applies: Family Helper itself, Settings, system components, Play Store, package installers and permission controllers, home/app-drawer replacements and anything without a launchable activity are never added, and the owner app cannot approve them even if they appear in a list.
- Saved labels are cosmetic. The phone re-resolves every approval against the installed package and the local Lock Task allowlist before it applies the policy, so an uninstalled or renamed app simply disappears.
- Catalog contents are visible in Firestore to the paired owner and phone (not to anyone else); they are not encrypted, so app names can be seen by project administrators.
- A slow or offline phone means a stale list. Refresh by opening Family Helper on the phone; deleting an app leaves a harmless stale entry until the next save.
- The run-time limit of 60 is a practical bound for a readable kiosk list and for the Firestore rule; it is not a security guarantee.

## Build and host the elder APK; obtain the exact checksum

1. In Android Studio use **Build → Generate Signed Bundle / APK → APK** for the `lock` module and sign it with a keystore you control. Keep the keystore and its passwords secure; use an appropriate release process. The build must contain the correct `android/lock/google-services.json` for `com.familyhelper.lock`. A debug APK can be used only for disposable tests (`./gradlew :lock:assembleDebug`); debug signing is not a release strategy.
2. Upload that exact signed APK to a public HTTPS endpoint under your control. Verify it is directly downloadable on the setup network and that the server does not modify it. If you rebuild or replace the APK, calculate a new checksum and regenerate the QR.
3. Compute the **SHA-256 of the entire APK**, encoded as URL-safe Base64 without padding (not the hex digest and not the signing-certificate fingerprint):

   ```sh
   openssl dgst -sha256 -binary path/to/lock.apk | openssl base64 -A | tr '+/' '-_' | tr -d '='; echo
   ```

   This produces 43 characters. Enter that value and the exact HTTPS APK URL in the owner app. Alternatively, a signature checksum may be supported by Android provisioning, but this app generates a **package checksum**, not a signature checksum.

## Android's QR format and provisioning sequence

The owner app generates a QR for a JSON object in Android's managed provisioning format. Placeholders below are explanatory only; use the QR generated by your owner app, not this example:

```json
{
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME": "com.familyhelper.lock/.LockAdminReceiver",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION": "https://your-domain.example/lock.apk",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM": "BASE64URL_SHA256_OF_THE_EXACT_SIGNED_APK",
  "android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED": true,
  "android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE": {
    "family_id": "32_HEX_CHARACTER_FAMILY_ID",
    "family_code": "32_HEX_CHARACTER_ONE_TIME_CODE",
    "family_key": "64_HEX_CHARACTER_PRIVATE_KEY",
    "manager": "Name visible to the phone user"
  }
}
```

The DPC component and Android extra names must match exactly. The extras bundle is passed to the app's policy-compliance activity during provisioning; it is **not** a public link. The family ID/code/key must be real values generated by the owner app. Wi-Fi credentials are not embedded. Android setup may prompt for network access before downloading the APK; OEM QR/setup behavior and supported provisioning modes differ.

1. With the elder's agreement, back up and factory reset the dedicated test phone. At the initial Android welcome screen, use the device's QR enrollment gesture (commonly tap the welcome screen six times), then scan the owner app's private QR. Follow Android's prompts to connect to Wi-Fi, download the APK and accept the system's fully managed-device disclosure. If the device lacks or rejects the QR path, consult its Android Enterprise provisioning documentation; scanning from an ordinary app **after** Android setup does not make an existing phone Device Owner.
2. Android invokes `GET_PROVISIONING_MODE`, then the app's `ADMIN_POLICY_COMPLIANCE` activity. Read the app's consent explanation together; verify the displayed manager name. Allow the visible notification, confirm the family values and tap **I understand — pair and continue**. The one-time Firebase family code is redeemed by an anonymous elder account. A valid encrypted PIN policy must sync before the screen finishes. If the code expires *before pairing*, generate another QR on the owner app; the owner can temporarily reveal its private details for manual entry in the setup screen. Use a trusted in-person channel only.
3. Finish Android's setup wizard. Open the Family Helper Protection home screen if it does not open automatically. It applies Device Owner policy, enters Lock Task and displays the notification. If enrollment fails or the user declines after Android has set Device Owner, the supported recovery for this prototype is to **factory reset**, which erases device data.
4. Tap an approved app, return to the managed home screen and verify status on the owner phone. To make changes on the elder device, enter the Owner PIN under **Owner options**. **Maintenance remains enabled** until **Re-enable protection** is tapped on the managed home screen. Home remains the managed app; maintenance offers available device launcher buttons for the app drawer.

## Physical-device test checklist

- [ ] Before reset, verify consent, backups, emergency contacts and reset/recovery procedure. Use a disposable test device.
- [ ] Verify package ID, HTTPS APK bytes and URL-safe checksum; scan the owner-generated QR in Android setup and confirm Android reports this app as Device Owner (`adb shell dpm list-owners` on an authorized test device).
- [ ] Decline/interrupt setup; verify no kiosk policy is silently applied before agreement and verify factory-reset recovery. Retry a failed pair with the same authenticated elder UID. Test an expired/used code.
- [ ] Verify the notification is visible on this OS, opens manager info and Request change, and test notification permission denial, channel disabling, reboot and force-stop behavior. Record any OS/OEM exceptions rather than claiming an unhideable notification.
- [ ] Verify the six default apps and several custom-package entries; test unavailable handlers, chooser behavior, Home, Recents, notification shade, Settings gear/long press, links and sharing flows. Confirm Store, Settings, app drawer and installs/uninstalls cannot be reached without the PIN.
- [ ] Try two wrong six-digit PINs, then a third: confirm the owner alert, 60-second cooldown, local persistence across process restart and no bypass via repeated taps. Test network-off alert delay. Set a new PIN remotely, confirm the device actually applied it before trying to use it, and test old/new PIN after offline/reconnect.
- [ ] Enter the correct PIN, open Settings, Play Store and app drawer, then return Home and re-enable protection. Confirm app installation/removal restrictions and kiosk mode return. Explicitly test what happens if maintenance is left on, the device reboots, or the app is killed.
- [ ] Send a request, approve one and deny another; verify decisions on the elder phone and that approval alone does not unlock. Test Firestore rules against unrelated authenticated users and FCM delivery in foreground/background.
- [ ] Test emergency calls and all accessibility needs independently. Validate owner status when the network and phone are turned off; expect stale/offline status rather than instant certainty. Verify the approved apps and device remain usable before any real use.

## Local verification

`cd backend/functions && npm ci && npm run build` checks backend TypeScript. Both Android apps were compiled in GitHub Actions using non-working Firebase placeholders; the resulting APKs were not published. `node --test tests/helper-protocol.test.mjs` exercises an independent Node implementation of the AES-GCM/PBKDF2 protocol, not the native Kotlin apps. A build with the real Firebase configuration, Firebase emulator authorization tests, QR provisioning and real-device kiosk/notification tests are still required.
