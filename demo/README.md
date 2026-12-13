# Interactive demo — cyber command center

A static, offline console that walks through the Family Helper consent model with two simulated phones. The interface is a dark command-center skin; the behaviour underneath is a small state machine that refuses actions the phones have not consented to.

```bash
cd demo
python3 -m http.server 8000
# http://localhost:8000
```

The page also works opened directly from disk (`file://`). No fonts, images, analytics or network calls are loaded; everything is HTML, CSS and canvas.

## Screens

- **Command Center** — live stats (sessions, frames, prompt denials, consents, uptime), the two phones, a merged activity feed and a frame-relay graph.
- **Dashboard** — per-phone status plus a consent matrix with a revoke button for each channel.
- **Terminal** — a real command parser over the same state machine. It prints a command, then the actual result; unsupported commands are refused and unknown commands say so.
- **Security Tools** — six cards whose status is computed from the current state, so a card cannot claim success when nothing changed.
- **Network / System / Devices / Logs / Settings / About** — honest instrumentation, real Firestore path reference, app catalog sample, downloadable JSON log, and preference switches.

## Terminal commands

```
help · status · metrics
consent <screen|assist|location|lost> <on|off>
share start|stop · assist ring|app|lock · lost mark|found
contact <number> · manager <name>
goto <section> · log elder|owner · log clear · reset
```

`share start` never starts capture by itself: it opens the simulated Android prompt and waits.

## Honesty rules enforced by the page

- The network panel counts any `fetch`, XHR, WebSocket, beacon or WebRTC attempt made after load; the expected value is **0**, and the only thing that can raise it is page code itself.
- System numbers (fps, cores, DPR, uptime, heap when exposed) are measured, not invented. Family-phone values are simulated and labelled.
- The capture dialog is explicitly a simulation of an Android-owned prompt. There is no code path that starts a session without it.
- Nothing captures screen, camera, audio, SMS, call logs, keystrokes or location, and nothing hides the app or its notifications.

## Accessibility and performance

- Skip link, focus-visible rings, ARIA current/expanded states, live regions for logs and toasts, keyboard-navigable terminal with history (↑/↓).
- Respects `prefers-reduced-motion`: skips the boot sequence and disables animation. The Settings screen can also reduce motion, disable output staggering, and stop the background canvas.
- Background rendering pauses when the tab is hidden and is capped at 1.5× device pixel ratio; animation uses one `requestAnimationFrame` loop for the grid, rain and particles.

## Tests

A jsdom smoke test is kept with the repository test suite:

```bash
node --test tests/demo-ui.test.mjs
```

It loads the page, drives the terminal and buttons, and asserts that consent gates hold, that stopping works from either side, and that the page makes zero network requests. It is a logic test, not a visual regression test; nothing here has been checked in a real browser or on a phone in this environment.
