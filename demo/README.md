# Interactive demo (website)

A static, offline walkthrough of the Family Helper consent flow: one mock Elder phone, one mock Owner phone, and a simulated Android capture dialog.

Open `index.html` directly in a browser, or serve the folder:

```bash
cd demo
python3 -m http.server 8000
# http://localhost:8000
```

## What it demonstrates

- **Screen sharing:** allow → Android dialog (cancel or start) → live frames on the owner side with an "updated Ns ago" staleness label → Stop from the phone, End from the owner, or the 30-minute cap.
- **Remote assistance:** the phone must enable it; ring/open-app/lock requests produce visible notices and the owner only sees that Android accepted the request.
- **Location:** separate consent, separate off switch, approximate map pin.
- **Lost phone:** separate consent, owner marks lost, then marks found.
- **Two logs:** the phone's own session log and the owner's history, so both sides are visible at once.

## What it deliberately is not

- Not the Android app, not a build, not installable, and not connected to Firebase.
- Not proof of device behaviour: Android's real dialog, foreground-service rules, Doze, vendor battery limits and OEM kiosk behaviour can differ from this simulation.
- It contains no covert capture, no accessibility keylogging, no SMS/call-log reading, and no way to hide the app, its icon or its notifications. Those are not part of this project.
- The frames on the owner side are drawn on a canvas; nothing on your machine is captured and nothing is uploaded.

See [SCREEN_SHARE_PHASE4.md](../SCREEN_SHARE_PHASE4.md) and [PHASE4_LOST_PHONE.md](../PHASE4_LOST_PHONE.md) for what the code actually implements and what it cannot guarantee.
