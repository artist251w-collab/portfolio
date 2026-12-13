# Building the Family Helper test APKs

There are two Android apps: the Elder Device Owner app (`com.familyhelper.lock`) and the Owner app (`com.familyhelper.owner`). The repository contains a prototype, **not** a finished or device-tested safety application. In particular live screen view, remote control and identification photos are not implemented. See [PHASE4_LOST_PHONE.md](PHASE4_LOST_PHONE.md).

## Before building

1. In the same Firebase project, register two Android apps with the package names above. In Firebase project settings, download a `google-services.json` configuration for each. A single JSON containing both Android clients also works if supplied for both. These files are app configuration, not a Firebase Admin/service-account private key; **never upload a service-account key, password, signing keystore or private key**.
2. Enable the Firebase services and deploy the backend and rules using [APP_LOCK_PHASE1.md](APP_LOCK_PHASE1.md) and [LOCATION_SOS_PHASE3.md](LOCATION_SOS_PHASE3.md). An APK without the configured and deployed backend cannot pair or provide the cloud features. Deployment can incur charges.
3. These instructions produce debug-signed test APKs, not a Play Store release. Test only on dedicated devices. The Elder app requires Android 12+ and managed-device provisioning; installing its APK alone does not enroll the phone. Provisioning a device can require a factory reset and erase data; do not reset an everyday phone without consent and backup. Existing installations require the same signing certificate for an update.

## Android Studio / local computer

Place each downloaded JSON file in `android/lock/google-services.json` or `android/owner/google-services.json`. Install JDK 17, Android Studio, SDK Platform 35 and build tools, then from a terminal:

```sh
cd android
./gradlew :lock:assembleDebug :owner:assembleDebug
```

If successful, the output files are `android/lock/build/outputs/apk/debug/lock-debug.apk` and `android/owner/build/outputs/apk/debug/owner-debug.apk`. Follow the Phase 1 guide to set up the Owner and provision the Elder test device. The build has not been verified in this environment and may require fixes.

## GitHub Actions option

The repository includes `.github/workflows/android-apks.yml` as an **unrun** build workflow. It builds on a push to this session's branch, or by manual workflow dispatch once the workflow is available on GitHub's default branch. When no Firebase files are configured, it can check compilation using deliberately non-working placeholder settings, but does not publish an APK. It does not deploy Firebase.

1. The repository is public. Pushing changes makes the source code public. Do not push until you agree. Workflow artifacts and APKs may be accessible to people with repository or Actions access, and each APK embeds its Firebase app configuration; Firebase rules, not secrecy of app configuration, protect data.
2. In repository **Settings → Secrets and variables → Actions**, add the **contents** of each Firebase Android configuration file as a separate repository secret: `FIREBASE_LOCK_GOOGLE_SERVICES_JSON` for the Elder app, and `FIREBASE_OWNER_GOOGLE_SERVICES_JSON` for the Owner app. These are not GitHub credentials or service-account keys. Do not commit the JSON files.
3. After the workflow file and current source are pushed to this branch, open **Actions → Build Family Helper test APKs** and open the build triggered by the push. If the build succeeds, download the `Family-Helper-test-APKs` artifact from the run. If it fails, the workflow log identifies the build failure and no APK should be assumed to exist. Artifacts expire after seven days.

The workflow compiled both Android apps in GitHub Actions with non-working Firebase placeholders. It did not publish APKs. A build with your Firebase configuration still remains to be run. A successful build alone does not verify Firebase rules, Device Owner protection, notifications, location or device safety.
