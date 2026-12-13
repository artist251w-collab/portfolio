/* Family Helper — interactive, offline demo.
 * Everything is simulated in this page: fake family, fake frames, fake Android dialog.
 * No network calls, no real capture, no Firebase. Screen snapshots are drawn on a canvas
 * "app" so you can see exactly what a low-resolution frame of a family phone would look like.
 */
(() => {
  'use strict';

  const $ = (id) => document.getElementById(id);
  const clockFmt = new Intl.DateTimeFormat([], { hour: '2-digit', minute: '2-digit' });

  const state = {
    screenConsent: false,
    sharing: false,
    sessionId: '',
    sessionStartedAt: 0,
    frames: 0,
    lastFrameAt: 0,
    captureApproved: false,
    assistConsent: false,
    assistEnabled: false,
    locationConsent: false,
    locationActive: false,
    lostConsent: false,
    lost: false,
    contact: '+91 98765 43210',
    appOpen: false,
    ringUntil: 0,
    logs: { elder: [], owner: [] },
    frameHistory: [],
    pendingPrompt: null
  };

  const el = {
    elderNotifs: $('elder-notifs'),
    shareState: $('share-state'),
    shareHint: $('share-hint'),
    shareActions: $('share-actions'),
    assistState: $('assist-state'),
    assistActions: $('assist-actions'),
    locState: $('loc-state'),
    locActions: $('loc-actions'),
    lostState: $('lost-state'),
    lostActions: $('lost-actions'),
    elderLog: $('elder-log'),
    ownerLog: $('owner-log'),
    liveDot: $('live-dot'),
    ownerCanvas: $('owner-canvas'),
    ownerEmpty: $('owner-empty'),
    frameAge: $('frame-age'),
    sessionMeta: $('session-meta'),
    ownerShareActions: $('owner-share-actions'),
    locOwnerState: $('loc-owner-state'),
    ownerLocActions: $('owner-loc-actions'),
    assistOwnerState: $('assist-owner-state'),
    ownerAssistActions: $('owner-assist-actions'),
    lostOwnerState: $('lost-owner-state'),
    ownerLostActions: $('owner-lost-actions'),
    mapPin: $('map-pin'),
    mapCaption: $('map-caption'),
    previewNote: $('preview-note'),
    protectionPill: $('protection-pill'),
    scrim: $('scrim'),
    dlgTitle: $('dlg-title'),
    dlgBody: $('dlg-body'),
    dlgStart: $('dlg-start'),
    dlgCancel: $('dlg-cancel'),
    elderCanvas: $('elder-canvas')
  };

  const elderCtx = el.elderCanvas.getContext('2d');
  const ownerCtx = el.ownerCanvas.getContext('2d');

  const log = (who, text) => {
    const time = clockFmt.format(new Date());
    state.logs[who].unshift(`${time} · ${text}`);
    if (state.logs[who].length > 30) state.logs[who].length = 30;
    renderLog(who);
  };

  const renderLog = (who) => {
    const list = who === 'elder' ? el.elderLog : el.ownerLog;
    list.innerHTML = state.logs[who]
      .map((line) => {
        const [time, ...rest] = line.split(' · ');
        return `<li><span class="t">${time}</span>${escapeHtml(rest.join(' · '))}</li>`;
      })
      .join('');
  };

  const escapeHtml = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

  /* ---------------------------------------------------------------- drawing */

  const drawElderScreen = (blur) => {
    const w = el.elderCanvas.width, h = el.elderCanvas.height;
    // background app: a simple chat/settings screen
    elderCtx.save();
    elderCtx.fillStyle = '#eef2f7';
    elderCtx.fillRect(0, 0, w, h);
    elderCtx.fillStyle = '#dfe7f0';
    elderCtx.fillRect(0, 0, w, 26);
    elderCtx.fillStyle = '#9aa8b6';
    elderCtx.font = '600 11px sans-serif';
    elderCtx.fillText('Messages', 10, 17);
    elderCtx.fillStyle = '#ffffff';
    elderCtx.strokeStyle = '#e2e8f0';
    for (let i = 0; i < 4; i += 1) {
      const y = 36 + i * 28;
      elderCtx.beginPath();
      elderCtx.roundRect ? elderCtx.roundRect(10, y, w - 20, 22, 6) : elderCtx.rect(10, y, w - 20, 22);
      elderCtx.fill();
      elderCtx.stroke();
      elderCtx.fillStyle = i % 2 ? '#c7d2de' : '#aebccb';
      elderCtx.fillRect(16, y + 7, (w - 60) * (0.4 + i * 0.12), 6);
      elderCtx.fillStyle = '#ffffff';
    }
    elderCtx.restore();
    if (blur) {
      el.elderCanvas.classList.add('blurred');
      el.previewNote.textContent = 'captured · low resolution';
    } else {
      el.elderCanvas.classList.remove('blurred');
      el.previewNote.textContent = 'local preview';
    }
  };

  const drawOwnerFrame = () => {
    const w = el.ownerCanvas.width, h = el.ownerCanvas.height;
    ownerCtx.fillStyle = '#dfe7f0';
    ownerCtx.fillRect(0, 0, w, h);
    // deliberately low-res look: scaled-down drawing with blocky text
    ownerCtx.fillStyle = '#ffffff';
    for (let i = 0; i < 4; i += 1) {
      ownerCtx.fillRect(12, 46 + i * 32, w - 24, 26);
    }
    ownerCtx.fillStyle = '#c7d2de';
    for (let i = 0; i < 4; i += 1) {
      ownerCtx.fillRect(20, 55 + i * 32, (w - 90) * (0.45 + i * 0.1), 7);
    }
    ownerCtx.fillStyle = '#e6ecf3';
    ownerCtx.fillRect(0, 0, w, 32);
    ownerCtx.fillStyle = '#8b98a5';
    ownerCtx.font = '600 13px sans-serif';
    ownerCtx.fillText('Messages', 14, 22);
    // timestamp strip makes staleness visible
    ownerCtx.fillStyle = '#0b0f14aa';
    ownerCtx.fillRect(w - 78, h - 24, 70, 17);
    ownerCtx.fillStyle = '#ffffff';
    ownerCtx.font = '10px monospace';
    ownerCtx.fillText(clockFmt.format(new Date()), w - 70, h - 12);
  };

  /* ------------------------------------------------------- elder notifications */

  const renderNotifs = () => {
    const items = [];
    if (state.sharing) {
      items.push(`<div class="notif danger" role="status">
        <span class="ico">▣</span>
        <div class="txt"><strong>Screen sharing with Anita</strong>
        <div class="sub">Your screen is visible. This stays until you tap Stop. Android also shows its own indicator.</div></div>
        <button class="stop" data-action="stop-share" type="button">Stop</button>
      </div>`);
    }
    if (state.ringUntil > Date.now()) {
      items.push(`<div class="notif"><span class="ico">🔔</span><div class="txt"><strong>Ringing requested by Anita</strong><div class="sub">Visible request · stops by itself</div></div></div>`);
    }
    if (state.lost) {
      items.push(`<div class="notif" role="alert"><span class="ico">🔒</span><div class="txt"><strong>Phone marked lost</strong><div class="sub">Lock screen shows ${escapeHtml(state.contact)}</div></div></div>`);
    }
    el.elderNotifs.innerHTML = items.join('');
  };

  /* ------------------------------------------------------------ elder controls */

  const renderElder = () => {
    // protection pill
    el.protectionPill.className = 'pill ' + (state.lost ? 'bad' : 'ok');
    el.protectionPill.textContent = state.lost ? 'Marked lost · locked' : 'Protected by Family Helper';

    // screen sharing
    if (state.sharing) {
      el.shareState.textContent = 'Sharing now';
      el.shareState.className = 'state on';
      el.shareHint.textContent = 'Session active. The notification, this banner and Android’s capture indicator stay visible.';
      el.shareActions.innerHTML = `<button class="danger" data-action="stop-share" type="button">Stop sharing now</button>`;
    } else if (state.screenConsent) {
      el.shareState.textContent = 'Allowed';
      el.shareState.className = 'state on';
      el.shareHint.textContent = 'Your family member can ask to view your screen. Android’s approval screen appears every time and you can refuse.';
      el.shareActions.innerHTML = `
        <button class="primary" data-action="request-capture" type="button">Ask Android to start sharing</button>
        <button class="secondary" data-action="revoke-screen" type="button">Never allow</button>`;
    } else {
      el.shareState.textContent = 'Not allowed';
      el.shareState.className = 'state off';
      el.shareHint.textContent = 'Your family member cannot ask to view your screen.';
      el.shareActions.innerHTML = `<button class="primary" data-action="allow-screen" type="button">Allow screen sharing</button>`;
    }

    // assist
    el.assistState.textContent = state.assistEnabled ? 'On' : 'Off';
    el.assistState.className = 'state ' + (state.assistEnabled ? 'on' : 'off');
    el.assistActions.innerHTML = state.assistEnabled
      ? `<button class="secondary" data-action="assist-off" type="button">Turn off remote assistance</button>`
      : `<button class="secondary" data-action="assist-on" type="button">Enable remote assistance</button>`;

    // location
    el.locState.textContent = state.locationActive ? 'Sharing' : 'Off';
    el.locState.className = 'state ' + (state.locationActive ? 'on' : 'off');
    el.locActions.innerHTML = state.locationActive
      ? `<button class="secondary" data-action="loc-off" type="button">Stop location sharing</button>`
      : `<button class="secondary" data-action="loc-on" type="button">Start visible location sharing</button>`;

    // lost
    el.lostState.textContent = state.lostConsent ? (state.lost ? 'Lost · locked' : 'Allowed') : 'Off';
    el.lostState.className = 'state ' + (state.lostConsent ? 'on' : 'off');
    el.lostActions.innerHTML = state.lostConsent
      ? `<button class="secondary" data-action="lost-consent-off" type="button">Turn off lost-phone requests</button>`
      : `<button class="secondary" data-action="lost-consent-on" type="button">Allow lost-phone requests</button>`;

    drawElderScreen(state.sharing);
    renderNotifs();
  };

  /* ------------------------------------------------------------ owner controls */

  const renderOwner = () => {
    const live = state.sharing;
    el.liveDot.className = 'dot' + (live ? ' live' : '');
    el.ownerEmpty.hidden = live;

    if (!live) {
      // The real app deletes the single frame document when a session ends, so nothing lingers here.
      ownerCtx.fillStyle = '#f2f5f9';
      ownerCtx.fillRect(0, 0, el.ownerCanvas.width, el.ownerCanvas.height);
      el.frameAge.textContent = 'Waiting for a session. Only the phone user can start one.';
      el.frameAge.style.color = '';
      el.sessionMeta.innerHTML = `<span class="meta-chip">no active session</span>`;
      el.ownerShareActions.innerHTML = `<button class="secondary" disabled type="button">End session</button>`;
      el.ownerEmpty.hidden = false;
    } else {
      drawOwnerFrame();
      const ageMs = Date.now() - state.lastFrameAt;
      const ageS = Math.max(0, Math.round(ageMs / 1000));
      const stale = ageS > 5;
      el.frameAge.textContent = stale
        ? `Screen may have stopped updating · last frame ${ageS}s ago (encrypted snapshot, not video).`
        : `Updated ${ageS}s ago · low-resolution snapshot, not a video stream.`;
      el.frameAge.style.color = stale ? '#96201c' : '';
      const started = new Date(state.sessionStartedAt);
      const remain = Math.max(0, 30 - Math.floor((Date.now() - state.sessionStartedAt) / 60000));
      el.sessionMeta.innerHTML = `
        <span class="meta-chip">started ${clockFmt.format(started)}</span>
        <span class="meta-chip">${state.frames} frames</span>
        <span class="meta-chip ${remain <= 5 ? 'bad' : ''}">${remain} min left of 30</span>
        <span class="meta-chip">view-only</span>`;
      el.ownerShareActions.innerHTML = `<button class="danger" data-action="owner-end" type="button">End session</button>`;
    }

    el.locOwnerState.textContent = state.locationActive ? 'Sharing' : 'Off';
    el.locOwnerState.className = 'state ' + (state.locationActive ? 'on' : 'off');
    el.mapPin.classList.toggle('show', state.locationActive);
    el.mapCaption.textContent = state.locationActive
      ? 'Approx. area · encrypted on the phone'
      : 'Location sharing is off (or the phone has not consented)';
    el.ownerLocActions.innerHTML = state.locationActive
      ? `<button class="secondary" type="button" disabled>Waiting for next encrypted fix…</button>`
      : `<button class="secondary" type="button" disabled>Phone must turn on location sharing</button>`;

    el.assistOwnerState.textContent = state.assistEnabled ? 'Available' : 'Off';
    el.assistOwnerState.className = 'state ' + (state.assistEnabled ? 'on' : 'off');
    el.ownerAssistActions.innerHTML = state.assistEnabled
      ? `<button class="secondary" data-action="assist-ring" type="button">Ring</button>
         <button class="secondary" data-action="assist-app" type="button">Open Messages</button>
         <button class="secondary" data-action="assist-lock" type="button">Lock now</button>`
      : `<span class="hint">The phone user has not enabled remote assistance.</span>`;

    el.lostOwnerState.textContent = state.lost ? 'Marked lost' : 'Not marked lost';
    el.lostOwnerState.className = 'state ' + (state.lost ? 'busy' : 'off');
    el.ownerLostActions.innerHTML = state.lostConsent
      ? (state.lost
        ? `<button class="primary" data-action="lost-found" type="button">Mark found</button>`
        : `<button class="danger" data-action="lost-mark" type="button">Mark lost & lock</button>`)
      : `<span class="hint">The phone user has not allowed lost-phone requests.</span>`;
  };

  /* ---------------------------------------------------------------- actions */

  const actions = {
    'allow-screen': () => {
      state.screenConsent = true;
      log('elder', 'Screen sharing allowed; each session still needs Android’s approval.');
      log('owner', 'Phone allowed screen sharing (view-only). No session started.');
      render();
    },
    'revoke-screen': () => {
      state.screenConsent = false;
      stopSharing('Screen sharing permission withdrawn on the phone.', false);
      log('elder', 'Screen sharing permission turned off.');
      log('owner', 'Phone withdrew screen permission. Any live session ends.');
      render();
    },
    'request-capture': () => openCaptureDialog(),
    'stop-share': () => {
      stopSharing('You stopped screen sharing.', true);
    },
    'owner-end': () => {
      stopSharing('Anita ended the session from the owner app.', false);
      log('owner', 'You ended the session.');
      render();
    },
    'assist-on': () => {
      state.assistEnabled = true;
      log('elder', 'Remote assistance enabled. Visible requests only.');
      log('owner', 'Phone enabled remote assistance.');
      render();
    },
    'assist-off': () => {
      state.assistEnabled = false;
      state.ringUntil = 0;
      log('elder', 'Remote assistance turned off; pending requests stop.');
      log('owner', 'Phone turned remote assistance off.');
      render();
    },
    'loc-on': () => {
      state.locationConsent = true;
      state.locationActive = true;
      log('elder', 'Location sharing started; notification visible.');
      log('owner', 'Phone started location sharing.');
      render();
    },
    'loc-off': () => {
      state.locationActive = false;
      log('elder', 'Location sharing stopped.');
      log('owner', 'Phone stopped location sharing.');
      render();
    },
    'lost-consent-on': () => {
      state.lostConsent = true;
      log('elder', 'Lost-phone requests allowed (lock + public contact message).');
      log('owner', 'Phone allowed lost-phone requests.');
      render();
    },
    'lost-consent-off': () => {
      state.lostConsent = false;
      state.lost = false;
      log('elder', 'Lost-phone permission turned off; lock request cannot be applied.');
      log('owner', 'Phone withdrew lost-phone permission.');
      render();
    },
    'lost-mark': () => {
      if (!state.lostConsent) return;
      state.lost = true;
      log('owner', 'You marked the phone lost. Request queued; delivery is not guaranteed.');
      log('elder', 'Lost request applied by this phone: locked with public contact message.');
      render();
    },
    'lost-found': () => {
      state.lost = false;
      log('owner', 'Marked found. Lock request withdrawn.');
      log('elder', 'Marked found: lock screen message cleared, normal use restored.');
      render();
    },
    'assist-ring': () => {
      state.ringUntil = Date.now() + 6000;
      log('owner', 'Ring request sent.');
      log('elder', 'Visible ring request from Anita.');
      render();
      setTimeout(() => { if (state.ringUntil && Date.now() >= state.ringUntil) { state.ringUntil = 0; render(); } }, 6200);
    },
    'assist-app': () => {
      state.ringUntil = 0;
      state.appOpen = true;
      log('owner', 'Open Messages request sent.');
      log('elder', 'Notice shown: Anita is opening Messages. Android accepted the launch.');
      render();
    },
    'assist-lock': () => {
      state.appOpen = false;
      log('owner', 'Lock request sent.');
      log('elder', 'Notice shown, then Android locked the screen.');
      render();
    }
  };

  const openCaptureDialog = () => {
    if (state.sharing) return;
    state.pendingPrompt = 'capture';
    el.dlgTitle.textContent = 'Start recording or casting with Family Helper?';
    el.dlgBody.textContent = 'Your screen will be shown to Anita. Android shows its own indicator for the whole session, and a Stop button stays visible in Family Helper.';
    el.scrim.hidden = false;
    el.dlgStart.focus();
  };

  const closeDialog = () => {
    el.scrim.hidden = true;
    state.pendingPrompt = null;
  };

  el.dlgCancel.addEventListener('click', () => {
    closeDialog();
    log('elder', 'Screen capture was not approved; nothing was shared.');
    log('owner', 'No session started (system prompt cancelled).');
    render();
  });

  el.dlgStart.addEventListener('click', () => {
    if (state.pendingPrompt !== 'capture') return;
    closeDialog();
    if (!state.screenConsent) {
      log('elder', 'Android approved capture, but Family Helper permission was off; nothing shared.');
      render();
      return;
    }
    startSharing();
  });

  el.scrim.addEventListener('click', (ev) => {
    if (ev.target === el.scrim) {
      closeDialog();
      log('elder', 'Screen capture dialog dismissed.');
      render();
    }
  });

  const startSharing = () => {
    state.sharing = true;
    state.captureApproved = true;
    state.sessionId = Math.random().toString(16).slice(2, 10);
    state.sessionStartedAt = Date.now();
    state.frames = 0;
    log('elder', 'Session started after Android’s capture approval.');
    log('owner', 'Live session started; receiving encrypted frames.');
    render();
    stepFrame();
  };

  const stopSharing = (reason, byPhone) => {
    if (!state.sharing) {
      render();
      return;
    }
    state.sharing = false;
    state.captureApproved = false;
    state.sessionId = '';
    state.frames = 0;
    log('elder', reason);
    log('owner', byPhone ? `Session ended: ${reason}` : reason);
    render();
  };

  const stepFrame = () => {
    if (!state.sharing) return;
    if (Date.now() - state.sessionStartedAt > 30 * 60 * 1000) {
      stopSharing('The 30-minute session limit ended screen sharing.', true);
      return;
    }
    state.frames += 1;
    state.lastFrameAt = Date.now();
    renderOwner();
    setTimeout(stepFrame, 1200);
  };

  /* --------------------------------------------------------------- wiring */

  document.addEventListener('click', (ev) => {
    const btn = ev.target.closest('[data-action]');
    if (!btn) return;
    const action = actions[btn.dataset.action];
    if (action) action();
  });

  $('reset').addEventListener('click', () => {
    location.reload();
  });

  const render = () => {
    renderElder();
    renderOwner();
  };

  // live clocks + frame-age label
  setInterval(() => {
    const now = clockFmt.format(new Date());
    $('elder-clock').textContent = now;
    $('owner-clock').textContent = now;
    $('demo-clock').textContent = `Demo time ${new Date().toLocaleTimeString()}`;
    if (state.sharing) renderOwner();
    if (state.ringUntil && Date.now() >= state.ringUntil) { state.ringUntil = 0; renderNotifs(); }
  }, 1000);

  log('elder', 'Demo started. Everything below is simulated on this page.');
  log('owner', 'Demo started. Waiting for the phone user’s choices.');
  render();
})();
