# Phase 4 (partial): visible, consent-first screen viewing

> **Prototype only.** The screens in this slice have been compiled in GitHub Actions but **not run on a phone**. Android screen capture, the foreground-service rules, the Firestore rules and the encryption have not been tested on a device or in the rules emulator. Do not use this as a covert-monitoring or emergency product, and do not install it on someone else's phone.

This slice adds **view-only live screen sharing** to the existing Device Owner app (`android/lock`) and the Owner app (`android/owner`). It does not add remote touch or typing, accessibility/keystroke capture, microphone or camera use, or unattended access.

## What the phone user controls

1. **One-time opt-in on the phone.** `Screen sharing` → `Allow screen sharing` stores a local consent flag and a random *consent epoch* in encrypted preferences and publishes it to `screenConsent/current`. Nothing can be viewed before this.
2. **Android's own dialog for every session.** Tapping `Ask Android to start sharing` opens `MediaProjectionManager.createScreenCaptureIntent()`. If the person taps "Cancel", nothing starts, a `denied` entry is written to the visible session log, and no frame exists.
3. **A fixed notice for the whole session.** A foreground-service notification ("Screen sharing with <manager> … Tap Stop to end it now") with a **Stop sharing** action is posted before capture starts, and Android also shows its own capture indicator. The launcher shows a red banner with a Stop button too. If the notice channel is disabled, sharing refuses to start.
4. **Stop is immediate and local.** Stop, the notification action, the 30-minute cap, Android revoking capture, or the server marking the session ended all tear down the `VirtualDisplay`, delete `screenFrame/current`, write a log entry, and broadcast to the UI. Nothing survives the service being killed.
5. **Separate from the other consents.** Screen consent is independent of location (Phase 3), lost-phone requests, and remote assistance. Turning it off rotates the epoch and immediately invalidates a session the server would otherwise consider live.

## What the owner can do

- See whether a session is live, who ended it, and a session history (session metadata only — no stored screen content).
- Watch decrypted frames arriving from `screenFrame/current`, with an explicit "updated Ns ago" staleness label.
- **End session**, which marks the session ended, deletes the last frame and pushes the phone to stop.
- Nothing else: the viewer cannot start capture, tap, type, unlock, or read what was typed.

## Data flow and limits

- Frames are 360 px-wide JPEG snapshots every ~1.2 s, encrypted with the existing per-family AES-256-GCM key and AAD `familyId|screen|sessionId`.
- `beginScreenSession` (callable) requires the caller to be the paired phone, a matching consent epoch, and no other live session; it records `sessionId`, `epoch`, `state`, `startedAt` and a 30-minute `expiresAt`. The phone only starts capturing after the callable accepts.
- `validateScreenFrame` checks the envelope belongs to the live session and that the caller is the paired phone. `screenFrame/current` is a **single overwritten document**, so no screen history accumulates in Firestore; Firestore administrators still see ciphertext and metadata.
- `endScreenSession` may be called by either paired member and also writes a metadata-only history entry.

**Cannot be guaranteed:** Android may show protected/secure screens as blank and may change its indicators between versions; vendor background restrictions may kill the service; frames can silently stop while the session still looks live (the "updated Ns ago" label is the honest signal); a lost network, bad clock or Firebase rules change can make the session or frames fail; and no system can guarantee that a malicious owner does not screenshot what a consenting person shows. Frames are end-to-end encrypted but **metadata is visible to Firebase project administrators**. There is no App Check or rate limiting yet.

## Setup and test checklist

1. Complete Phase 1–3 setup, including `google-services.json` for both apps from the same Firebase project and the existing family key.
2. Deploy `firestore.rules` and the functions (`cd backend/functions && npm run build && firebase deploy`), including `beginScreenSession`, `validateScreenFrame`, `endScreenSession`.
3. Install the updated Elder and Owner debug builds on **disposable test phones**. Agree with the phone user before enabling anything.
4. On the phone: enable notifications, then `Screen sharing` → `Allow screen sharing`. Verify that nothing is visible from the owner app yet.
5. Phone: `Ask Android to start sharing`. Cancel the Android dialog — verify the owner sees no session and the log shows "not approved".
6. Repeat and approve. Verify all of: the notification and Stop action, the red in-app banner, Android's own capture indicator, the owner's first frame, the "updated Ns ago" counter, and blank output on a protected screen (e.g. a password field app).
7. Tap **Stop** on the phone; verify frames stop, the frame document is deleted, the owner's viewer clears, and the history entry says the phone stopped.
8. Repeat and tap **End session** in the owner app; verify the phone's capture and notification stop.
9. Leave a session for 30 minutes (or change the cap for the test) and verify it ends by itself.
10. Turn off notifications or the sharing channel and verify a new session refuses to start. Turn screen consent off during a live session and verify it ends.
11. Check the Firestore rules in the emulator: an unrelated account cannot read `screenConsent`, `screenSession`, `screenFrame`, `screenEvents`, and cannot write `screenSession`.
12. Watch battery and heat use on the test phone; frames and the foreground service cost battery, and the 30-minute cap is not a battery guarantee.

Nothing here replaces a supervised test with the person whose phone it is. See [PHASE4_LOST_PHONE.md](PHASE4_LOST_PHONE.md) for what remains unimplemented: identification photos, camera gating, remote touch/typing and photo authorization.
