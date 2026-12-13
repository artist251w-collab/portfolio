# Family Phone Guard

For the Android Device Owner app-lock prototype, see [APP_LOCK_PHASE1.md](APP_LOCK_PHASE1.md); its remote-action extension is in [REMOTE_ASSIST_PHASE2.md](REMOTE_ASSIST_PHASE2.md), and location/SOS is in [LOCATION_SOS_PHASE3.md](LOCATION_SOS_PHASE3.md); the **partial** Phase 4 lost-phone prototype and missing features are documented in [PHASE4_LOST_PHONE.md](PHASE4_LOST_PHONE.md). The separate, earlier screen-sharing prototype is documented in [FAMILY_HELPER.md](FAMILY_HELPER.md).

A **prototype** of a consent-based family phone companion: an Android Device Owner kiosk, an iOS owner dashboard, and Firebase services. It is not yet a production security product, a medical alert system, or a substitute for emergency calling. Read the limitations before provisioning a real phone. The two Android apps compiled in GitHub Actions with non-working Firebase placeholders; they have not been tested on devices. iOS has not been built here.

## What's here

```text
android/                         Kotlin / Jetpack Compose elder app, Gradle wrapper
  app/src/main/...               launcher, Device Owner, FCM, CameraX, WorkManager
ios/                             SwiftUI owner app (XcodeGen project specification)
  FamilyPhoneGuard/              Swift sources, Info.plist, entitlement
backend/functions/src/index.ts  callable functions, event notifications, offline check
firebase.json                    Firebase deployment configuration
firestore.rules, storage.rules    authorization and validation rules
```

The Android launcher offers Call, WhatsApp, Camera, Photos and SOS. With Device Owner provisioned, it sets Lock Task allowlisted packages, disables the Lock Task status/notification UI, applies install/uninstall and safe-boot restrictions, and sets itself as the persistent home app. It has a local PIN lock, duplicate-tap debounce on the main actions, multi-touch cancellation, a foreground idle timer, and a visible, optional security-photo flow after two wrong PINs. SOS is accessible even while child-locked. FCM commands are also stored in Firestore; they expire after five minutes, and unlock changes the child lock, not Device Owner policy. The dashboard reads status and activity, receives push notifications, and supports home/away geofencing.

### Important platform and prototype limitations

- **No automatic payment-attempt detection or photo:** Lock Task blocks apps outside its allowlist, including the listed payment apps, when correctly configured. Android does not report every blocked app launch to this app. Consequently there is no reliable payment-attempt event, photo, or push notification. The backend can carry a `blocked_attempt` event but the launcher does not invent one. Likewise it does not observe all settings-change attempts or activity inside other apps. It logs launcher taps, wrong PINs, its own kiosk/consent changes, photos and SOS only.
- **Kiosk is device-dependent.** Use a fully managed, dedicated phone. Android OEM behavior, default dialer/gallery/camera choices, allowed apps' own screens and deep links can affect containment. Allowed packages are resolved from the installed defaults and refreshed on launcher resume; resolve and test them carefully. Resolver/chooser and prohibited packages are excluded, so an action may be unavailable until a suitable default is set before provisioning. WhatsApp and system apps must already be installed; installing updates can require maintenance. No claim is made that every settings screen or escape is blocked on every OEM. Screen pinning is not equivalent to Device Owner. A factory reset can remove management.
- **PIN and idle are limited to this app.** The 30-second timer sets the launcher child lock; it cannot monitor touches in or reliably bring the phone back from other apps. Multi-touch suppression and repeated-tap debounce are best-effort, not global input filtering. PIN attempts and throttling are not hardened against app restarts or physical attacks. The PIN hash uses PBKDF2 with a random salt stored on the device; no secure recovery UI is implemented.
- **Photos are never secret.** During setup the elder may separately consent to security photos; the launcher visibly displays whether they are on and offers withdrawal. After two wrong PINs, a visible front-camera screen appears and takes a photo after a short delay if it is still in the foreground and has permission; leaving the app cancels the camera session. Camera permission, hardware, connectivity, lifecycle changes or upload failure can prevent a photo. This is not background or stealth capture. No microphone permission is requested. Withdrawing consent prevents new photos but does not delete existing ones.
- **SOS is best effort.** It queues an SOS event immediately and sends a second event if a location fix becomes available. Firestore, FCM, the network, permissions and device power can delay or prevent delivery; the button does not call emergency services. Test a separate emergency plan.
- **Status and commands are estimates.** WorkManager is scheduled at least every 15 minutes but Android may defer it. The UI calls a check-in within 30 minutes “recently online”; a scheduled function checks for stale status every 15 minutes. An offline notification only means a check-in was missed—not that the device was switched off. FCM can be delayed, dropped, or restricted by the OS; remote lock cannot reliably bring the launcher to the foreground over another app. Commands are acknowledged before execution, so interruption can lose an action. Ring uses the alarm stream for 10 seconds and attempts to restore its volume, subject to OS policy and Do Not Disturb.
- **Home region events are opportunistic.** iOS needs Always location authorization, Location Services, background capability, and a supported device. Transitions and background execution may be delayed or missed, and force-quitting or connectivity changes can prevent immediate sync. At home only individual wrong-PIN notifications are muted; photos and urgent alerts remain enabled. Away enables all implemented event notifications. The backend does not know a mode has changed until the app syncs it.
- **Not end-to-end encrypted.** Firebase provides TLS in transit and Google-managed encryption at rest. Firestore/Storage rules restrict client access to the paired authenticated users, but Firebase/Google Cloud infrastructure and project administrators can access data; the elder phone also creates and reads its family events. Do not interpret this as “only I can access it.” The code does not sell data or include advertising/analytics SDKs, but Google/Firebase process data under their terms. Push notification text may appear on lock screens. Secure the owner account and Google Cloud project, enforce MFA, and review provider terms and regional requirements. The current prototype has no retention/deletion UI, account recovery, device revocation/re-pairing workflow, App Check enforcement, or abuse/rate limiting; it is not ready for sensitive real-world deployment without those controls and a security/privacy review.

## Prerequisites

- Firebase project on the Blaze plan for Cloud Functions, Cloud Scheduler, and current Cloud Storage requirements. Charges may apply.
- Android 9+ dedicated test phone with Google Play services, USB debugging, and Android Studio (JDK 17, Android SDK 35). Device Owner enrollment below requires a freshly reset device with **no existing users/accounts/work profile**. Factory reset erases data: back up first and obtain the elder's informed consent.
- macOS, Xcode 15 or later, an iPhone on iOS 16+, XcodeGen (`brew install xcodegen`), and an Apple Developer account with Push Notifications enabled. APNs and background region monitoring should be tested on a physical device, not assumed to work in a simulator.
- Node.js 20, Firebase CLI (`npm install -g firebase-tools`), and rights to deploy to the Firebase project. The Gradle wrapper downloads Gradle 8.7 on first use.

## 1. Create and configure Firebase

1. Create a Firebase project. Enable **Authentication → Email/Password** and **Anonymous**, create Firestore in production mode and a Cloud Storage bucket. The apps assume the default Firestore database and default Firebase region (`us-central1`) for callable functions. Choose the Firestore region deliberately; deployed data/function regions and costs matter.
2. Add an Android app with package ID `com.familyphoneguard.elder`. Download `google-services.json` into `android/app/`. Add an Apple app with bundle ID `com.familyphoneguard.owner`, and download `GoogleService-Info.plist` into `ios/FamilyPhoneGuard/`. Both are intentionally ignored by Git. If changing either identifier, change the corresponding project configuration and register a matching Firebase app.
3. In Apple Developer, create an App ID with Push Notifications, and an APNs authentication key (`.p8`). In Firebase project settings → Cloud Messaging upload the APNs key, key ID, and team ID. Use the right Apple team and provisioning profile in Xcode. The checked-in entitlement is for development; configure the appropriate APNs environment when archiving for distribution.
4. From the repository root:

   ```sh
   firebase login
   firebase use --add                  # select your project and alias it, e.g. default
   cd backend/functions
   npm ci
   npm run build
   cd ../..
   firebase deploy --only firestore:rules,firestore:indexes,storage,functions
   ```

   Enable any APIs requested by the CLI. Firebase deploy creates a scheduled job for the offline check. Do not deploy permissive test rules. Functions use the Admin SDK on the server; owner notification tokens live in a server-only collection. Firestore/Storage rules grant access based on the family document's server-managed UIDs. Test the rules with the Firebase Emulator Suite and an independent security review before real use.

## 2. Build the iOS owner app

1. Put the downloaded `GoogleService-Info.plist` in `ios/FamilyPhoneGuard/` **before** generating the project. From `ios/`, run `xcodegen generate`; open `FamilyPhoneGuard.xcodeproj` in Xcode. The generator includes the Firebase plist as an app resource. Confirm it appears in the target's Copy Bundle Resources.
2. Select your Apple team under Signing & Capabilities. Confirm Push Notifications and Background Modes (Location updates and Remote notifications) capabilities and the APNs entitlement match your signing profile. Xcode resolves the Firebase Swift package on first build.
3. Run on the iPhone. Allow notifications. Create an email/password owner account, then tap **Create family and pairing code**. Record the displayed **family ID** separately so you can restore this family after signing in on another installation. Enter the entire `familyID:secret` code on the elder phone within 15 minutes. The 128-bit secret is single-use and only its hash is stored server-side. If it expires before pairing, use **Generate a pairing code for an unpaired phone**; a paired device cannot be replaced through this prototype's UI.
4. For home mode, enter your home's latitude/longitude and a 100–1000 m radius on the dashboard. Grant Location Services access and upgrade to **Always** in Settings when prompted. iOS decides when to deliver region changes. Reopen the app if the displayed mode seems stale. Location here is the owner's phone location for geofence monitoring, not continuous backend tracking.

## 3. Install and provision the Android elder app

1. Factory reset the **dedicated test phone**. Complete initial setup **without adding a Google account or other profile**. Set up its default dialer, gallery, camera, and WhatsApp as appropriate before restrictions; availability depends on the device. A managed Play/enterprise deployment can provision Device Owner via an enterprise enrollment flow instead of ADB; that is outside this prototype.
2. Open `android/` in Android Studio, let Gradle sync, and install the debug app via Android Studio, or run:

   ```sh
   cd android
   ./gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   adb shell dpm set-device-owner com.familyphoneguard.elder/.AdminReceiver
   ```

   Run `adb shell dpm list-owners` to verify enrollment. If `set-device-owner` reports existing accounts/users or an existing owner, do not proceed as if protected: remove the accounts if possible or reset and start over. Device Owner must be set before pairing.
3. Open Family Phone Guard. With the elder, read the disclosure, optionally check the photo-consent box, grant the requested camera/location/notification permissions, enter the owner pairing code and a 6–12 digit PIN, then tap **Pair and start**. The app signs in anonymously and binds that identity to the owner family once. PIN and consent are local to the phone. Camera consent is optional and can later be withdrawn from the launcher. The app enters Lock Task and reapplies its policies on resume. Confirm the notification shade, Settings, Play Store, payment apps and uninstall are not accessible **on this specific device**, and that the five intended actions work. Do not rely on the restrictions if any check fails.
4. To test, open each allowed action; return to the launcher and wait 30 seconds; try two wrong PINs with and without consent; press SOS outdoors; and use each owner command. Verify activity, location when available, photos, APNs alerts, check-ins and geofence transitions on real devices. Test with no network and with denied permissions. Never test SOS as if it were an emergency service.

## Operations and recovery

- Android `adb shell dpm remove-active-admin ...` generally works only for a test-only admin and is not a reliable removal path for this release-style app. Plan for factory reset/re-enrollment as the supported recovery path; that erases device data. Do not deploy before agreeing on a recovery plan. The owner Unlock command unlocks the app's child lock only and cannot remove device management.
- Sign into the same owner account and enter the saved family ID to restore the dashboard. The prototype supports one elder device and one owner push token per family. Losing/reinstalling the elder app changes its anonymous identity; re-pairing/revocation and PIN reset need an administrator-managed recovery implementation.
- Existing Firestore events and Storage photos are retained until a project administrator deletes them. Design and implement an explicit retention/deletion and consent withdrawal policy before real deployment. Avoid putting secrets in logs, screenshots, or pairing messages.
- Android background processing and iOS geofencing are not exact timers. Consult device battery-optimization settings and OS documentation; never promise continuous monitoring.

## Verification in this repository

`cd backend/functions && npm ci && npm run build` type-checks the functions. Native builds require Android/iOS SDKs and project-specific Firebase configuration; device, APNs, rules-emulator, accessibility, kiosk escape and security testing remain necessary. This repository does not include credentials or a configured Firebase project.

## Interactive web demo

`demo/` contains a self-contained, clickable preview of both apps (no build step, no network calls). Run it locally with:

```sh
cd demo && python3 -m http.server 8000
```

Then open http://localhost:8000. The two phone screens are wired together in the page, so pairing, SOS, location, change requests and lock can be tried without Firebase or an APK.

### Cyber mode

The demo header has a **◈ Cyber mode** toggle that restyles the whole console with a neon-on-black
command-center theme (matrix rain, perspective grid, glass panels, glow). It lives entirely in
`demo/cyber.css` plus a small canvas renderer and only toggles a `body.cyber` class, so no markup,
state or behaviour changes. The preference is stored locally and animations are disabled when the
device requests reduced motion. The Android apps are not affected.
