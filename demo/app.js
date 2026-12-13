/* Family Helper — cyber command center demo.
 *
 * Rules this file follows:
 *  - Every control changes real demo state; the same renderer draws both phones and every panel,
 *    so nothing can display "success" unless the state actually moved.
 *  - System numbers (fps, cores, uptime, request count) are measured here, never invented.
 *  - Family-phone values are simulated and labelled as such.
 *  - No network: no fetch/XHR/WebSocket/beacon anywhere in this file.
 *  - The screen-capture dialog is a mock of an Android-owned prompt; the page cannot skip it.
 */
(() => {
  'use strict';

  /* Honest self-monitoring: count any network attempt this page makes. The demo intends zero. */
  const net = { requests: 0 };
  const flagNetwork = (kind, url) => {
    net.requests += 1;
    const box = document.getElementById('net-requests');
    if (box) box.textContent = String(net.requests);
    console.warn('[demo] unexpected network use:', kind, url);
  };
  try {
    const nativeFetch = window.fetch;
    if (nativeFetch) window.fetch = function (...args) { flagNetwork('fetch', args[0]); return nativeFetch.apply(this, args); };
    const nativeOpen = window.XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function (method, url, ...rest) { flagNetwork('xhr', url); return nativeOpen.call(this, method, url, ...rest); };
    if (window.WebSocket) { const NativeWS = window.WebSocket; window.WebSocket = function (url, ...rest) { flagNetwork('websocket', url); return new NativeWS(url, ...rest); }; window.WebSocket.prototype = NativeWS.prototype; }
    if (navigator.sendBeacon) { const nativeBeacon = navigator.sendBeacon.bind(navigator); navigator.sendBeacon = (url, data) => { flagNetwork('beacon', url); return nativeBeacon(url, data); }; }
    if (window.RTCPeerConnection) { const NativePC = window.RTCPeerConnection; window.RTCPeerConnection = function (...args) { flagNetwork('webrtc', 'peer connection'); return new NativePC(...args); }; window.RTCPeerConnection.prototype = NativePC.prototype; }
  } catch (_) { /* instrumentation is best-effort; see the Network Monitor page */ }

  const $ = (id) => document.getElementById(id);
  const on = (node, ev, fn) => node && node.addEventListener(ev, fn);
  const clockFmt = new Intl.DateTimeFormat([], { hour: '2-digit', minute: '2-digit' });
  const timeFmt = new Intl.DateTimeFormat([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });
  const now = () => Date.now();
  const clamp = (n, lo, hi) => Math.min(hi, Math.max(lo, n));

  // matchMedia exists in every modern browser; guard it for old embedded webviews and test harnesses.
  const mq = typeof window.matchMedia === 'function' ? window.matchMedia('(prefers-reduced-motion: reduce)') : { matches: false };
  const prefs = { reduceMotion: false, typing: true, background: true };
  prefs.reduceMotion = mq.matches;

  const state = {
    startedAt: now(),
    screenConsent: false,
    screenEpoch: '',
    sharing: false,
    sessionId: '',
    sessionStartedAt: 0,
    sessionCount: 0,
    frames: 0,
    denials: 0,
    frameTimes: [],
    assistEnabled: false,
    locationActive: false,
    lostConsent: false,
    lost: false,
    contact: '+91 98765 43210',
    manager: 'Anita',
    lastAction: 'idle',
    pendingPrompt: false,
    section: 'command',
    logs: { elder: [], owner: [] },
    metrics: { fps: 0 }
  };

  /* ───────────────────────────── utilities ───────────────────────────── */

  const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

  const toast = (text, kind = '') => {
    const box = $('toasts');
    if (!box) return;
    const el = document.createElement('div');
    el.className = 'toast ' + kind;
    el.textContent = text;
    box.appendChild(el);
    setTimeout(() => el.remove(), 4200);
  };

  const log = (who, text) => {
    const entry = { t: now(), who, text };
    state.logs[who].unshift(entry);
    if (state.logs[who].length > 120) state.logs[who].length = 120;
    renderLogs();
    renderFeed();
  };

  const ageText = (ms) => {
    const s = Math.max(0, Math.round(ms / 1000));
    if (s < 60) return `${s}s`;
    const m = Math.floor(s / 60);
    return `${m}m ${s % 60}s`;
  };

  /* ───────────────────────────── boot ───────────────────────────── */

  const bootLines = [
    'loading local shell…',
    'no network requested',
    'consent model: 4 independent channels',
    'capture prompt: android-owned (simulated)',
    'renderer: canvas + css 3d',
    'ready'
  ];

  const runBoot = () => {
    const boot = $('boot');
    if (!boot) return;
    if (prefs.reduceMotion) { boot.classList.add('done'); startAmbient(); return; }
    let i = 0;
    const line = $('boot-line'), fill = $('boot-fill');
    const step = () => {
      if (i >= bootLines.length) {
        setTimeout(() => { boot.classList.add('done'); startAmbient(); }, 320);
        return;
      }
      line.textContent = bootLines[i];
      fill.style.width = `${Math.round(((i + 1) / bootLines.length) * 100)}%`;
      i += 1;
      setTimeout(step, 260);
    };
    setTimeout(step, 220);
    setTimeout(() => { boot.classList.add('done'); startAmbient(); }, 5200);
  };

  on($('boot-skip'), 'click', () => {
    $('boot').classList.add('done');
    startAmbient();
  });

  /* ───────────────────────── background canvas ─────────────────────────────
     One canvas: perspective grid, matrix rain, drifting particles. Paused when the
     tab is hidden or the user disables the background. Capped at 1.5x DPR. */

  const bg = { canvas: $('bg'), ctx: null, w: 0, h: 0, dpr: 1, running: false, raf: 0, cols: [], parts: [], t: 0 };

  const setupBackground = () => {
    const c = bg.canvas;
    if (!c) return;
    bg.ctx = c.getContext('2d');
    const resize = () => {
      bg.dpr = clamp(window.devicePixelRatio || 1, 1, 1.5);
      bg.w = Math.floor(window.innerWidth);
      bg.h = Math.floor(window.innerHeight);
      c.width = Math.floor(bg.w * bg.dpr);
      c.height = Math.floor(bg.h * bg.dpr);
      c.style.width = bg.w + 'px';
      c.style.height = bg.h + 'px';
      bg.ctx.setTransform(bg.dpr, 0, 0, bg.dpr, 0, 0);
      const colCount = Math.floor(bg.w / 26);
      bg.cols = Array.from({ length: colCount }, () => ({
        y: Math.random() * bg.h,
        speed: 18 + Math.random() * 42,
        glyphs: Array.from({ length: 10 }, () => String.fromCharCode(0x30a0 + Math.floor(Math.random() * 96))),
        alpha: 0.16 + Math.random() * 0.3
      }));
      bg.parts = Array.from({ length: Math.floor(bg.w / 34) }, () => ({
        x: Math.random() * bg.w, y: Math.random() * bg.h,
        vx: (Math.random() - 0.5) * 5, vy: -3 - Math.random() * 8,
        r: 0.6 + Math.random() * 1.5, red: Math.random() < 0.14, a: 0.15 + Math.random() * 0.4
      }));
    };
    resize();
    window.addEventListener('resize', resize, { passive: true });
  };

  const drawBackground = (dt) => {
    const { ctx, w, h } = bg;
    if (!ctx) return;
    bg.t += dt;
    ctx.clearRect(0, 0, w, h);

    // deep vignette
    const g = ctx.createRadialGradient(w * 0.5, h * 0.12, 40, w * 0.5, h * 0.5, Math.max(w, h) * 0.9);
    g.addColorStop(0, 'rgba(0,255,65,0.055)');
    g.addColorStop(0.55, 'rgba(0,0,0,0)');
    g.addColorStop(1, 'rgba(0,0,0,0)');
    ctx.fillStyle = g;
    ctx.fillRect(0, 0, w, h);

    // perspective floor grid
    ctx.save();
    const horizon = h * 0.62;
    ctx.strokeStyle = 'rgba(0,255,65,0.10)';
    ctx.lineWidth = 1;
    const vpx = w / 2;
    for (let i = -14; i <= 14; i += 1) {
      const x = vpx + i * (w / 12);
      ctx.beginPath();
      ctx.moveTo(vpx + i * 14, horizon);
      ctx.lineTo(x, h + 20);
      ctx.stroke();
    }
    const scroll = (bg.t * 0.35) % 1;
    for (let i = 0; i < 16; i += 1) {
      const p = (i + scroll) / 16;
      const y = horizon + Math.pow(p, 2.4) * (h - horizon + 40);
      ctx.globalAlpha = 0.05 + p * 0.14;
      ctx.beginPath();
      ctx.moveTo(0, y);
      ctx.lineTo(w, y);
      ctx.stroke();
    }
    ctx.restore();

    // matrix rain
    ctx.save();
    ctx.font = '13px ui-monospace, monospace';
    bg.cols.forEach((col, idx) => {
      col.y += col.speed * dt;
      if (col.y > h + 140) col.y = -Math.random() * 220;
      col.glyphs.forEach((ch, row) => {
        const y = col.y - row * 15;
        if (y < -20 || y > h + 20) return;
        const fade = (1 - row / col.glyphs.length) * col.alpha;
        ctx.fillStyle = row === 0 ? `rgba(180,255,190,${Math.min(0.85, fade + 0.35)})` : `rgba(0,255,65,${fade})`;
        ctx.fillText(ch, idx * 26 + 4, y);
      });
      if (Math.random() < 0.04) col.glyphs[Math.floor(Math.random() * col.glyphs.length)] = String.fromCharCode(0x30a0 + Math.floor(Math.random() * 96));
    });
    ctx.restore();

    // particles
    ctx.save();
    bg.parts.forEach((p) => {
      p.x += p.vx * dt; p.y += p.vy * dt;
      if (p.y < -10) { p.y = h + 10; p.x = Math.random() * w; }
      if (p.x < -10) p.x = w + 10;
      if (p.x > w + 10) p.x = -10;
      ctx.beginPath();
      ctx.fillStyle = p.red ? `rgba(255,0,51,${p.a})` : `rgba(57,255,20,${p.a})`;
      ctx.arc(p.x, p.y, p.r, 0, Math.PI * 2);
      ctx.fill();
    });
    ctx.restore();
  };

  const startAmbient = () => {
    if (bg.running || !bg.ctx) return;
    if (!prefs.background || prefs.reduceMotion || document.hidden) { drawStill(); return; }
    bg.running = true;
    let last = performance.now();
    const tick = (t) => {
      if (!bg.running) return;
      const dt = Math.min(0.05, (t - last) / 1000);
      last = t;
      drawBackground(dt);
      sampleFps(dt);
      bg.raf = requestAnimationFrame(tick);
    };
    bg.raf = requestAnimationFrame(tick);
  };
  const stopAmbient = () => { bg.running = false; cancelAnimationFrame(bg.raf); };
  const drawStill = () => {
    if (!bg.ctx) return;
    bg.ctx.clearRect(0, 0, bg.w, bg.h);
    const g = bg.ctx.createRadialGradient(bg.w / 2, bg.h * 0.1, 40, bg.w / 2, bg.h * 0.5, Math.max(bg.w, bg.h));
    g.addColorStop(0, 'rgba(0,255,65,0.05)');
    g.addColorStop(1, 'rgba(0,0,0,0)');
    bg.ctx.fillStyle = g;
    bg.ctx.fillRect(0, 0, bg.w, bg.h);
  };
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) { stopAmbient(); $('sys-paused').textContent = 'yes'; }
    else { startAmbient(); $('sys-paused').textContent = 'no'; }
  });

  const sampleFps = (dt) => {
    const fps = 1 / Math.max(dt, 0.0001);
    state.metrics.fps = state.metrics.fps ? state.metrics.fps * 0.92 + fps * 0.08 : fps;
  };

  /* ───────────────────────────── drawing ───────────────────────────── */

  const elderCanvas = $('elder-canvas');
  const ownerCanvas = $('owner-canvas');
  const elderCtx = elderCanvas.getContext('2d');
  const ownerCtx = ownerCanvas.getContext('2d');

  const drawElderScreen = (captured) => {
    const w = elderCanvas.width, h = elderCanvas.height;
    const x = elderCtx;
    x.fillStyle = '#070d09';
    x.fillRect(0, 0, w, h);
    x.fillStyle = 'rgba(0,255,65,.08)';
    x.fillRect(0, 0, w, 24);
    x.fillStyle = '#9fe6b4';
    x.font = '600 10px ui-monospace, monospace';
    x.fillText('MESSAGES', 8, 16);
    for (let i = 0; i < 4; i += 1) {
      const y = 34 + i * 26;
      x.fillStyle = 'rgba(0,255,65,.05)';
      x.strokeStyle = 'rgba(0,255,65,.18)';
      x.beginPath();
      if (x.roundRect) x.roundRect(8, y, w - 16, 20, 5); else x.rect(8, y, w - 16, 20);
      x.fill();
      x.stroke();
      x.fillStyle = `rgba(160,240,180,${0.22 + i * 0.07})`;
      x.fillRect(14, y + 7, (w - 56) * (0.38 + i * 0.12), 5);
    }
    x.strokeStyle = 'rgba(0,255,65,.4)';
    x.lineWidth = 1;
    x.strokeRect(0.5, 0.5, w - 1, h - 1);
    if (captured) {
      elderCanvas.classList.add('blurred');
      $('preview-note').textContent = 'captured · low-res';
    } else {
      elderCanvas.classList.remove('blurred');
      $('preview-note').textContent = 'local preview';
    }
  };

  const drawOwnerFrame = () => {
    const w = ownerCanvas.width, h = ownerCanvas.height;
    const x = ownerCtx;
    x.fillStyle = '#050b07';
    x.fillRect(0, 0, w, h);
    x.fillStyle = 'rgba(0,255,65,.08)';
    x.fillRect(0, 0, w, 30);
    x.fillStyle = '#9fe6b4';
    x.font = '600 12px ui-monospace, monospace';
    x.fillText('MESSAGES', 10, 20);
    for (let i = 0; i < 4; i += 1) {
      const y = 42 + i * 32;
      x.fillStyle = 'rgba(0,255,65,.05)';
      x.strokeStyle = 'rgba(0,255,65,.16)';
      x.beginPath();
      if (x.roundRect) x.roundRect(10, y, w - 20, 25, 6); else x.rect(10, y, w - 20, 25);
      x.fill();
      x.stroke();
      x.fillStyle = `rgba(160,240,180,${0.2 + i * 0.06})`;
      x.fillRect(18, y + 9, (w - 80) * (0.42 + i * 0.1), 7);
    }
    // honest staleness strip
    x.fillStyle = 'rgba(3,5,4,.85)';
    x.fillRect(w - 90, h - 26, 82, 18);
    x.fillStyle = '#00ff41';
    x.font = '10px ui-monospace, monospace';
    x.fillText(timeFmt.format(new Date()), w - 82, h - 13);
  };

  const clearOwnerFrame = () => {
    ownerCtx.fillStyle = '#070d09';
    ownerCtx.fillRect(0, 0, ownerCanvas.width, ownerCanvas.height);
    ownerCtx.strokeStyle = 'rgba(255,0,51,.22)';
    ownerCtx.strokeRect(0.5, 0.5, ownerCanvas.width - 1, ownerCanvas.height - 1);
    ownerCtx.fillStyle = '#6d8377';
    ownerCtx.font = '11px ui-monospace, monospace';
    ownerCtx.fillText('NO FRAME', 12, 22);
  };

  /* ───────────────────────────── notifications ───────────────────────────── */

  const renderNotifs = () => {
    const items = [];
    if (state.sharing) {
      items.push(`<div class="notif danger" role="status">
        <span class="ico" aria-hidden="true">▣</span>
        <div class="txt"><strong>Screen sharing with ${esc(state.manager)}</strong>
        <div class="sub">Your screen is visible. Stays until you tap Stop. Android also shows its own indicator.</div></div>
        <button class="stop" data-action="stop-share" type="button">Stop</button></div>`);
    }
    if (state.lost) {
      items.push(`<div class="notif" role="alert"><span class="ico" aria-hidden="true">▮</span>
        <div class="txt"><strong>Phone marked lost</strong>
        <div class="sub">Lock screen shows ${esc(state.contact)}</div></div></div>`);
    }
    $('elder-notifs').innerHTML = items.join('');
  };

  /* ───────────────────────────── renderers ───────────────────────────── */

  const consentCount = () => [state.screenConsent, state.assistEnabled, state.locationActive, state.lostConsent].filter(Boolean).length;

  const renderElder = () => {
    const pill = $('protection-pill');
    pill.className = 'pill ' + (state.lost ? 'bad' : 'ok');
    pill.textContent = state.lost ? 'Marked lost · locked · contact shown' : 'Protected by Family Helper';

    // screen sharing
    const ss = $('share-state');
    if (state.sharing) {
      ss.textContent = 'Sharing now'; ss.className = 'state busy';
      $('share-hint').textContent = 'Session active. Notification, banner and Android’s capture indicator stay visible.';
      $('share-actions').innerHTML = `<button class="btn danger" data-action="stop-share" type="button">Stop sharing now</button>`;
    } else if (state.screenConsent) {
      ss.textContent = 'Allowed'; ss.className = 'state on';
      $('share-hint').textContent = 'Available to ask. Android’s approval screen appears every session and you can refuse.';
      $('share-actions').innerHTML = `<button class="btn primary" data-action="request-capture" type="button">Ask Android to start sharing</button>
        <button class="btn ghost" data-action="revoke-screen" type="button">Never allow</button>`;
    } else {
      ss.textContent = 'Not allowed'; ss.className = 'state off';
      $('share-hint').textContent = 'Your family member cannot ask to view your screen.';
      $('share-actions').innerHTML = `<button class="btn primary" data-action="allow-screen" type="button">Allow screen sharing</button>`;
    }

    $('assist-state').textContent = state.assistEnabled ? 'On' : 'Off';
    $('assist-state').className = 'state ' + (state.assistEnabled ? 'on' : 'off');
    $('assist-actions').innerHTML = state.assistEnabled
      ? `<button class="btn ghost" data-action="assist-off" type="button">Turn off remote assistance</button>`
      : `<button class="btn ghost" data-action="assist-on" type="button">Enable remote assistance</button>`;

    $('loc-state').textContent = state.locationActive ? 'Sharing' : 'Off';
    $('loc-state').className = 'state ' + (state.locationActive ? 'on' : 'off');
    $('loc-actions').innerHTML = state.locationActive
      ? `<button class="btn ghost" data-action="loc-off" type="button">Stop location sharing</button>`
      : `<button class="btn ghost" data-action="loc-on" type="button">Start visible location sharing</button>`;

    $('lost-state').textContent = state.lostConsent ? (state.lost ? 'Lost · locked' : 'Allowed') : 'Off';
    $('lost-state').className = 'state ' + (state.lostConsent ? (state.lost ? 'busy' : 'on') : 'off');
    $('lost-actions').innerHTML = state.lostConsent
      ? `<button class="btn ghost" data-action="lost-consent-off" type="button">Turn off lost-phone requests</button>`
      : `<button class="btn ghost" data-action="lost-consent-on" type="button">Allow lost-phone requests</button>`;

    drawElderScreen(state.sharing);
    renderNotifs();
    return true;
  };

  const renderOwner = () => {
    const live = state.sharing;
    $('live-dot').className = 'dot' + (live ? ' live' : '');

    if (!live) {
      clearOwnerFrame();
      $('owner-empty').hidden = false;
      $('frame-age').textContent = 'Waiting for a session. Only the phone user can start one.';
      $('frame-age').style.color = '';
      $('session-meta').innerHTML = `<span class="meta-chip">no active session</span>`;
      $('owner-share-actions').innerHTML = `<button class="btn ghost" type="button" disabled>End session</button>`;
    } else {
      $('owner-empty').hidden = true;
      drawOwnerFrame();
      const ageS = Math.round((now() - (state.frameTimes[state.frameTimes.length - 1] || state.sessionStartedAt)) / 1000);
      const stale = ageS > 5;
      $('frame-age').textContent = stale
        ? `Screen may have stopped updating · last frame ${ageS}s ago (encrypted snapshot, not video).`
        : `Updated ${ageS}s ago · low-resolution snapshot, not a video stream.`;
      $('frame-age').style.color = stale ? '#ff0033' : '';
      const remain = Math.max(0, 30 - Math.floor((now() - state.sessionStartedAt) / 60000));
      $('session-meta').innerHTML = `
        <span class="meta-chip">started ${clockFmt.format(new Date(state.sessionStartedAt))}</span>
        <span class="meta-chip">${state.frames} frames</span>
        <span class="meta-chip ${remain <= 5 ? 'bad' : ''}">${remain} min of 30</span>
        <span class="meta-chip">view-only</span>`;
      $('owner-share-actions').innerHTML = `<button class="btn danger" data-action="owner-end" type="button">End session</button>`;
    }

    $('loc-owner-state').textContent = state.locationActive ? 'Sharing' : 'Off';
    $('loc-owner-state').className = 'state ' + (state.locationActive ? 'on' : 'off');
    $('map-pin').classList.toggle('show', state.locationActive);
    $('map-caption').textContent = state.locationActive ? 'Approx. area · encrypted on the phone' : 'Location sharing is off';
    $('owner-loc-actions').innerHTML = state.locationActive
      ? `<button class="btn ghost" type="button" disabled>Waiting for next encrypted fix…</button>`
      : `<button class="btn ghost" type="button" disabled>Phone must turn on location sharing</button>`;

    $('assist-owner-state').textContent = state.assistEnabled ? 'Available' : 'Off';
    $('assist-owner-state').className = 'state ' + (state.assistEnabled ? 'on' : 'off');
    $('owner-assist-actions').innerHTML = state.assistEnabled
      ? `<button class="btn ghost" data-action="assist-ring" type="button">Ring</button>
         <button class="btn ghost" data-action="assist-app" type="button">Open Messages</button>
         <button class="btn ghost" data-action="assist-lock" type="button">Lock now</button>`
      : `<span class="hint">Phone has not enabled remote assistance.</span>`;

    $('lost-owner-state').textContent = state.lost ? 'Marked lost' : 'Not marked lost';
    $('lost-owner-state').className = 'state ' + (state.lost ? 'busy' : 'off');
    $('owner-lost-actions').innerHTML = state.lostConsent
      ? (state.lost
        ? `<button class="btn primary" data-action="lost-found" type="button">Mark found</button>`
        : `<button class="btn danger" data-action="lost-mark" type="button">Mark lost &amp; lock</button>`)
      : `<span class="hint">Phone has not allowed lost-phone requests.</span>`;
    return true;
  };

  const renderLogs = () => {
    const list = (entries) => entries.map((e) => `<li><span class="t">${timeFmt.format(new Date(e.t))}</span>${esc(e.text)}</li>`).join('') || '<li><span class="t">—</span>no entries yet</li>';
    const e = list(state.logs.elder), o = list(state.logs.owner);
    if ($('elder-log')) $('elder-log').innerHTML = e;
    if ($('owner-log')) $('owner-log').innerHTML = o;
    const ef = $('elder-log-full'), of = $('owner-log-full');
    if (ef) ef.innerHTML = e;
    if (of) of.innerHTML = o;
    if ($('log-elder-count')) $('log-elder-count').textContent = `${state.logs.elder.length}`;
    if ($('log-owner-count')) $('log-owner-count').textContent = `${state.logs.owner.length}`;
  };

  const renderFeed = () => {
    const feed = $('feed');
    if (!feed) return;
    const merged = [
      ...state.logs.elder.map((e) => ({ ...e, side: 'elder' })),
      ...state.logs.owner.map((e) => ({ ...e, side: 'owner' }))
    ].sort((a, b) => b.t - a.t).slice(0, 24);
    feed.innerHTML = merged.map((e) => `<li><span class="ft">${timeFmt.format(new Date(e.t))}</span>
      <span class="fw"><span class="who ${e.side === 'elder' ? 'e' : 'o'}">${e.side === 'elder' ? 'phone' : 'owner'}</span>${esc(e.text)}</span></li>`).join('')
      || '<li><span class="fw">Nothing yet. Tap something on the phone.</span></li>';
  };

  const renderStats = () => {
    $('stat-sessions').textContent = state.sessionCount;
    $('stat-frames').textContent = state.frames;
    $('stat-denials').textContent = state.denials;
    $('stat-consents').textContent = `${consentCount()}/4`;
    $('stat-uptime').textContent = ageText(now() - state.startedAt);
    const chip = $('chip-session');
    chip.className = 'chip' + (state.sharing ? ' live' : '');
    chip.innerHTML = `<span class="dot"></span>${state.sharing ? 'Screen sharing live' : 'No active session'}`;
  };

  const renderMatrix = () => {
    const set = (id, text, yes) => { const n = $(id); if (!n) return; n.textContent = text; n.className = yes ? 'yes' : 'no'; };
    set('m-screen-consent', state.screenConsent ? 'allowed' : 'off', state.screenConsent);
    set('m-screen-owner', state.sharing ? 'viewing now' : state.screenConsent ? 'can request (prompt each time)' : 'cannot start', state.sharing);
    set('m-assist-consent', state.assistEnabled ? 'enabled' : 'off', state.assistEnabled);
    set('m-assist-owner', state.assistEnabled ? 'ring / open / lock' : 'no actions', state.assistEnabled);
    set('m-loc-consent', state.locationActive ? 'sharing' : 'off', state.locationActive);
    set('m-loc-owner', state.locationActive ? 'receiving fixes' : 'no fixes', state.locationActive);
    set('m-lost-consent', state.lostConsent ? 'allowed' : 'off', state.lostConsent);
    set('m-lost-owner', state.lostConsent ? (state.lost ? 'phone locked' : 'can request lock') : 'cannot request', state.lost);
  };

  const renderDashboard = () => {
    const setState = (id, text, cls) => { const n = $(id); if (!n) return; n.textContent = text; n.className = 'state ' + (cls || ''); };
    setState('dash-elder-state', state.lost ? 'locked' : 'protected', state.lost ? 'busy' : 'on');
    setState('dash-owner-state', state.sharing ? 'viewing' : 'idle', state.sharing ? 'busy' : 'off');
    $('dash-elder-kv').innerHTML = [
      ['Screen consent', state.screenConsent ? 'allowed' : 'off'],
      ['Sharing now', state.sharing ? 'yes' : 'no'],
      ['Remote assistance', state.assistEnabled ? 'on' : 'off'],
      ['Location', state.locationActive ? 'sharing' : 'off'],
      ['Lost-phone lock', state.lostConsent ? (state.lost ? 'applied' : 'allowed') : 'off'],
      ['Lock screen contact', state.lost ? esc(state.contact) : '—']
    ].map(([k, v]) => `<li><span>${k}</span><b>${v}</b></li>`).join('');
    $('dash-owner-kv').innerHTML = [
      ['Live session', state.sharing ? 'active' : 'none'],
      ['Frames received', String(state.frames)],
      ['Prompt cancellations', String(state.denials)],
      ['View-only', 'yes'],
      ['Control / typing', 'not implemented'],
      ['Photos', 'not implemented']
    ].map(([k, v]) => `<li><span>${k}</span><b>${v}</b></li>`).join('');
    renderMatrix();
  };

  const renderDevices = () => {
    const appList = [
      ['com.android.mms', 'Messages'], ['com.android.dialer', 'Phone'], ['com.google.android.youtube', 'YouTube'],
      ['com.whatsapp', 'WhatsApp'], ['com.android.camera', 'Camera'], ['com.android.gallery', 'Gallery'],
      ['com.spotify.music', 'Spotify'], ['com.google.android.apps.maps', 'Maps']
    ];
    $('dev-elder-kv').innerHTML = [
      ['Pairing', 'paired (demo)'],
      ['Kiosk', 'active'],
      ['Owner PIN required to exit', 'yes'],
      ['Approved apps', `${appList.length} of 60 max`],
      ['Installed apps hidden', 'never']
    ].map(([k, v]) => `<li><span>${k}</span><b>${v}</b></li>`).join('');
    $('dev-owner-kv').innerHTML = [
      ['Account', 'owner@example.invalid'],
      ['FCM token', 'not used in demo'],
      ['Live session', state.sharing ? 'active' : 'none'],
      ['Last action', esc(state.lastAction)]
    ].map(([k, v]) => `<li><span>${k}</span><b>${v}</b></li>`).join('');
    $('applist').innerHTML = appList.map(([pkg, label]) => `<li><b>${esc(label)}</b>${esc(pkg)}</li>`).join('');
  };

  const renderTools = () => {
    const tools = [
      { id: 'share', icon: '<rect x="2.5" y="4" width="15" height="11" fill="none" stroke="currentColor" stroke-width="1.4"/><path d="M2.5 15h15" stroke="currentColor" stroke-width="1.4"/>', title: 'Screen session', desc: 'Start or stop the view-only session. Start always requires the simulated Android prompt.', status: state.sharing ? 'live' : 'standby', cls: state.sharing ? 'on' : '', buttons: state.sharing ? [['Stop', 'stop-share', 'danger']] : [['Request capture', 'request-capture', 'primary']], out: `${state.frames} frames · cap 30 min` },
      { id: 'assist', icon: '<path d="M10 2.5v15M2.5 10h15" stroke="currentColor" stroke-width="1.4"/>', title: 'Remote assistance', desc: 'Ring, open an approved app or request lock. Phone must have enabled assistance.', status: state.assistEnabled ? 'enabled' : 'blocked by phone', cls: state.assistEnabled ? 'on' : 'blk', buttons: state.assistEnabled ? [['Ring', 'assist-ring', 'ghost'], ['Open', 'assist-app', 'ghost'], ['Lock', 'assist-lock', 'ghost']] : [['Enable on phone', 'assist-on', 'ghost']], out: `last: ${esc(state.lastAction)}` },
      { id: 'loc', icon: '<path d="M10 2.5a5.5 5.5 0 0 1 5.5 5.5c0 4-5.5 9.5-5.5 9.5S4.5 12 4.5 8A5.5 5.5 0 0 1 10 2.5z" fill="none" stroke="currentColor" stroke-width="1.3"/><circle cx="10" cy="8" r="1.6" fill="currentColor"/>', title: 'Location', desc: 'Continuous location needs phone consent; SOS is separate in the real app.', status: state.locationActive ? 'sharing' : 'no consent', cls: state.locationActive ? 'on' : 'blk', buttons: state.locationActive ? [['Stop on phone', 'loc-off', 'ghost']] : [['Start on phone', 'loc-on', 'ghost']], out: state.locationActive ? 'approx. area only' : 'no fixes available' },
      { id: 'lost', icon: '<path d="M6 3h8v14H6z" fill="none" stroke="currentColor" stroke-width="1.4"/><path d="M8.5 14.5h3" stroke="currentColor" stroke-width="1.4"/>', title: 'Lost phone', desc: 'Lock + public contact message. Mark found immediately clears both.', status: state.lost ? 'marked lost' : state.lostConsent ? 'allowed' : 'blocked by phone', cls: state.lost ? 'blk' : state.lostConsent ? 'on' : 'blk', buttons: state.lost ? [['Mark found', 'lost-found', 'primary']] : state.lostConsent ? [['Mark lost', 'lost-mark', 'danger']] : [['Allow on phone', 'lost-consent-on', 'ghost']], out: `contact: ${esc(state.contact)}` },
      { id: 'audit', icon: '<path d="M4 3.5h9l3 3v10H4z" fill="none" stroke="currentColor" stroke-width="1.4"/><path d="M6.5 8h7M6.5 11h7M6.5 14h4" stroke="currentColor" stroke-width="1.2"/>', title: 'Audit trail', desc: 'Every consent change and action is logged on both phones in this demo.', status: `${state.logs.elder.length + state.logs.owner.length} entries`, cls: 'on', buttons: [['Open logs', 'goto-logs', 'ghost']], out: 'export as JSON in Activity Logs' },
      { id: 'scope', icon: '<circle cx="10" cy="10" r="7" fill="none" stroke="currentColor" stroke-width="1.3"/><path d="M10 3v14M3 10h14" stroke="currentColor" stroke-width="1.1" stroke-dasharray="2 2"/>', title: 'Capability check', desc: 'What this build refuses to do, regardless of consent.', status: 'hard limits', cls: 'blk', buttons: [['What is refused', 'goto-about', 'ghost']], out: 'no keylogging · no hidden icon · no covert capture' }
    ];
    $('tools').innerHTML = tools.map((t) => `
      <article class="tool glass card-3d">
        <div class="tool-head">
          <span class="tool-ico" aria-hidden="true"><svg viewBox="0 0 20 20">${t.icon}</svg></span>
          <div><h3>${esc(t.title)}</h3><div class="status ${t.cls}">${esc(t.status)}</div></div>
        </div>
        <p>${esc(t.desc)}</p>
        <div class="btn-row">${t.buttons.map(([label, action, kind]) => `<button class="btn ${kind}" data-action="${action}" type="button">${esc(label)}</button>`).join('')}</div>
        <div class="out">${t.out}</div>
      </article>`).join('');
  };

  const renderSettings = () => {
    // Never fight the user's cursor: only sync fields that are not being edited.
    const managerField = $('settings-manager');
    if (document.activeElement !== managerField) managerField.value = state.manager;
    const contactField = $('settings-contact');
    if (document.activeElement !== contactField) contactField.value = state.contact;
    $('settings-motion').checked = prefs.reduceMotion;
    $('settings-typing').checked = prefs.typing;
    $('settings-bg').checked = prefs.background;
    $('manager-echo').textContent = state.manager;
    $('owner-family').textContent = `${state.manager}'s phone`;
  };

  const render = () => {
    renderElder();
    renderOwner();
    renderStats();
    renderFeed();
    renderDashboard();
    renderDevices();
    renderTools();
    renderSettings();
    renderSpark();
  };

  /* ───────────────────────── spark graph (real frame counts) ───────────────────────── */

  const sparkCtx = $('spark').getContext('2d');
  const renderSpark = () => {
    const w = $('spark').width, h = $('spark').height;
    sparkCtx.clearRect(0, 0, w, h);
    sparkCtx.strokeStyle = 'rgba(0,255,65,.12)';
    sparkCtx.lineWidth = 1;
    for (let i = 1; i < 4; i += 1) {
      sparkCtx.beginPath();
      sparkCtx.moveTo(0, (h / 4) * i);
      sparkCtx.lineTo(w, (h / 4) * i);
      sparkCtx.stroke();
    }
    const buckets = new Array(30).fill(0);
    const span = 60_000;
    const t0 = now() - span;
    state.frameTimes.forEach((t) => {
      if (t < t0) return;
      const idx = Math.min(29, Math.floor(((t - t0) / span) * 30));
      buckets[idx] += 1;
    });
    const max = Math.max(1, ...buckets);
    const bw = w / 30;
    buckets.forEach((v, i) => {
      const bh = (v / max) * (h - 8);
      sparkCtx.fillStyle = v > 0 ? 'rgba(0,255,65,.55)' : 'rgba(0,255,65,.10)';
      sparkCtx.fillRect(i * bw + 1, h - bh, Math.max(1, bw - 2), bh);
    });
    $('frame-rate').textContent = state.sharing ? `${state.frames} frames` : '0 fps';
  };

  /* ───────────────────────────── capture dialog ───────────────────────────── */

  const openCapture = () => {
    if (state.sharing) return;
    state.pendingPrompt = true;
    $('dlg-body').textContent = `Your screen will be shown to ${state.manager}. Android shows its own indicator for the whole session.`;
    $('scrim').hidden = false;
    $('dlg-cancel').focus();
  };
  const closeCapture = () => { $('scrim').hidden = true; state.pendingPrompt = false; };

  on($('dlg-cancel'), 'click', () => {
    closeCapture();
    state.denials += 1;
    log('elder', 'Screen capture was not approved; nothing was shared.');
    log('owner', 'No session started (prompt cancelled).');
    toast('Capture prompt cancelled — no session.', 'err');
    render();
  });
  on($('dlg-start'), 'click', () => {
    if (!state.pendingPrompt) return;
    closeCapture();
    if (!state.screenConsent) {
      log('elder', 'Android approved, but phone consent was off; nothing shared.');
      render();
      return;
    }
    startSharing();
  });
  on($('scrim'), 'click', (ev) => { if (ev.target === $('scrim')) { closeCapture(); log('elder', 'Capture dialog dismissed.'); render(); } });
  document.addEventListener('keydown', (ev) => { if (ev.key === 'Escape' && !$('scrim').hidden) { closeCapture(); render(); } });

  /* ───────────────────────────── session ───────────────────────────── */

  let frameTimer = 0;
  const startSharing = () => {
    if (state.sharing) return;
    state.sharing = true;
    state.sessionId = `${now().toString(16)}-${Math.random().toString(16).slice(2, 6)}`;
    state.sessionStartedAt = now();
    state.sessionCount += 1;
    state.frames = 0;
    state.frameTimes = [];
    state.lastAction = 'session started';
    log('elder', 'Session started after Android’s capture approval.');
    log('owner', 'Live session accepted; receiving encrypted frames.');
    toast('Session live — visible notice posted.');
    render();
    stepFrame();
  };

  const stopSharing = (reason, byPhone) => {
    clearTimeout(frameTimer);
    if (!state.sharing) { render(); return; }
    state.sharing = false;
    state.sessionId = '';
    state.lastAction = 'session ended';
    log('elder', reason);
    log('owner', byPhone ? `Session ended: ${reason}` : reason);
    toast(byPhone ? 'You stopped sharing.' : reason);
    render();
  };

  const stepFrame = () => {
    if (!state.sharing) return;
    if (now() - state.sessionStartedAt > 30 * 60 * 1000) { stopSharing('The 30-minute session limit ended screen sharing.', true); return; }
    state.frames += 1;
    state.frameTimes.push(now());
    if (state.frameTimes.length > 400) state.frameTimes.shift();
    renderOwner();
    renderStats();
    renderTools();
    renderSpark();
    frameTimer = setTimeout(stepFrame, 1200);
  };

  /* ───────────────────────────── actions ───────────────────────────── */

  const ACTIONS = {
    'allow-screen': () => { state.screenConsent = true; state.screenEpoch = String(now()); log('elder', 'Screen sharing allowed; each session still needs Android’s approval.'); log('owner', 'Phone allowed screen sharing (view-only).'); render(); },
    'revoke-screen': () => {
      state.screenConsent = false;
      log('elder', 'Screen sharing permission withdrawn.');
      if (state.sharing) stopSharing('Screen permission withdrawn on the phone.', false);
      log('owner', 'Phone withdrew screen permission.');
      render();
    },
    'request-capture': () => {
      if (!state.screenConsent) { toast('Allow screen sharing on the phone first.', 'err'); return; }
      openCapture();
    },
    'stop-share': () => stopSharing('You stopped screen sharing.', true),
    'owner-end': () => { log('owner', 'Owner ended the session.'); stopSharing('Owner ended the session from the dashboard.', false); },
    'assist-on': () => { state.assistEnabled = true; state.lastAction = 'assist enabled'; log('elder', 'Remote assistance enabled (visible requests only).'); log('owner', 'Phone enabled remote assistance.'); render(); },
    'assist-off': () => { state.assistEnabled = false; state.lastAction = 'assist disabled'; log('elder', 'Remote assistance turned off; pending requests stop.'); log('owner', 'Phone turned assistance off.'); render(); },
    'assist-ring': () => { if (!state.assistEnabled) return; state.lastAction = 'ring requested'; log('owner', 'Ring request sent.'); log('elder', 'Visible ring request from owner.'); toast('Ring request — phone shows a visible notice.'); render(); },
    'assist-app': () => { if (!state.assistEnabled) return; state.lastAction = 'open app requested'; log('owner', 'Open Messages requested.'); log('elder', 'Notice: owner is opening Messages. Android accepted the launch.'); render(); },
    'assist-lock': () => { if (!state.assistEnabled) return; state.lastAction = 'lock requested'; log('owner', 'Lock request sent.'); log('elder', 'Notice shown, then Android locked the screen.'); render(); },
    'loc-on': () => { state.locationActive = true; state.lastAction = 'location on'; log('elder', 'Location sharing started; notification visible.'); log('owner', 'Phone started location sharing.'); render(); },
    'loc-off': () => { state.locationActive = false; state.lastAction = 'location off'; log('elder', 'Location sharing stopped.'); log('owner', 'Phone stopped location sharing.'); render(); },
    'lost-consent-on': () => { state.lostConsent = true; state.lastAction = 'lost consent on'; log('elder', 'Lost-phone requests allowed (lock + public contact).'); log('owner', 'Phone allowed lost-phone requests.'); render(); },
    'lost-consent-off': () => { state.lostConsent = false; state.lost = false; state.lastAction = 'lost consent off'; log('elder', 'Lost-phone permission off; lock request cannot apply.'); log('owner', 'Phone withdrew lost-phone permission.'); render(); },
    'lost-mark': () => {
      if (!state.lostConsent) { toast('The phone has not allowed lost-phone requests.', 'err'); return; }
      state.lost = true; state.lastAction = 'marked lost';
      log('owner', `Marked lost. Contact ${state.contact} will be public on the lock screen.`);
      log('elder', `Lost request applied locally: locked, showing ${state.contact}.`);
      render();
    },
    'lost-found': () => { state.lost = false; state.lastAction = 'marked found'; log('owner', 'Marked found; lock request withdrawn.'); log('elder', 'Marked found: lock message cleared, normal use restored.'); render(); },
    'goto-logs': () => { go('logs'); },
    'goto-about': () => { go('about'); }
  };

  document.addEventListener('click', (ev) => {
    const target = ev.target.closest('[data-action],[data-goto],[data-section]');
    if (!target) return;
    if (target.dataset.section) { go(target.dataset.section); return; }
    if (target.dataset.goto) { go(target.dataset.goto); return; }
    const fn = ACTIONS[target.dataset.action];
    if (fn) fn();
  });

  /* ───────────────────────────── navigation ───────────────────────────── */

  const SECTIONS = {
    command: ['command center', 'CYBER COMMAND CENTER'],
    dashboard: ['dashboard', 'FAMILY DASHBOARD'],
    terminal: ['terminal', 'LOCAL DEMO TERMINAL'],
    tools: ['security tools', 'SECURITY TOOLS'],
    network: ['network monitor', 'NETWORK MONITOR'],
    system: ['system monitor', 'SYSTEM MONITOR'],
    devices: ['device manager', 'DEVICE MANAGER'],
    logs: ['activity logs', 'ACTIVITY LOGS'],
    settings: ['settings', 'SETTINGS'],
    about: ['about', 'ABOUT']
  };

  const go = (section) => {
    if (!SECTIONS[section]) return;
    state.section = section;
    Object.keys(SECTIONS).forEach((key) => {
      const view = $(`view-${key}`);
      if (view) view.hidden = key !== section;
    });
    document.querySelectorAll('.nav-item').forEach((btn) => {
      if (btn.dataset.section === section) btn.setAttribute('aria-current', 'page');
      else btn.removeAttribute('aria-current');
    });
    $('view-kicker').textContent = SECTIONS[section][0];
    $('view-title').textContent = SECTIONS[section][1];
    if (window.innerWidth <= 880) closeNav();
    if (section === 'terminal') setTimeout(() => $('terminal-input').focus(), 60);
    if (section === 'logs') renderLogs();
    if (section === 'system') renderSystem();
    if (section === 'network') renderNetworkPanel();
  };

  const openNav = () => {
    $('sidebar').classList.add('open');
    $('menu-btn').setAttribute('aria-expanded', 'true');
    const bd = document.createElement('div');
    bd.className = 'sidebar-backdrop';
    bd.id = 'sidebar-backdrop';
    bd.addEventListener('click', closeNav);
    document.body.appendChild(bd);
  };
  const closeNav = () => {
    $('sidebar').classList.remove('open');
    $('menu-btn').setAttribute('aria-expanded', 'false');
    $('sidebar-backdrop')?.remove();
  };
  on($('menu-btn'), 'click', () => ($('sidebar').classList.contains('open') ? closeNav() : openNav()));
  on($('side-reset'), 'click', () => location.reload());
  on($('settings-reset'), 'click', () => location.reload());

  /* ───────────────────────────── terminal ───────────────────────────── */

  const termOut = $('terminal-output');
  const termInput = $('terminal-input');
  const history = [];
  let historyIndex = -1;

  const print = (text, cls = '') => {
    const line = document.createElement('div');
    line.className = 'ln ' + cls;
    line.textContent = text;
    termOut.appendChild(line);
    termOut.scrollTop = termOut.scrollHeight;
  };
  const printLines = (lines, cls = '') => {
    if (!prefs.typing) { lines.forEach((l) => print(l, cls)); return; }
    lines.forEach((line, i) => setTimeout(() => print(line, cls), i * 45));
  };

  const helpText = () => [
    'available commands:',
    '  help                                  this list',
    '  status                                full demo state',
    '  consent <screen|assist|location|lost> <on|off>',
    '  share start|stop                      start opens the simulated Android prompt',
    '  assist ring|app|lock                  requires phone assistance enabled',
    '  lost mark|found                       requires lost consent',
    '  contact <number>                      public lock-screen contact',
    '  manager <name>                        manager name on the phone',
    '  metrics                               real browser metrics',
    '  goto <section>                        switch view',
    '  log elder|owner | log clear',
    '  reset'
  ];

  const statusText = () => [
    `screen consent : ${state.screenConsent ? 'allowed' : 'off'}`,
    `sharing        : ${state.sharing ? `live (${state.frames} frames)` : 'no'}`,
    `assistance     : ${state.assistEnabled ? 'enabled' : 'off'}`,
    `location       : ${state.locationActive ? 'sharing' : 'off'}`,
    `lost consent   : ${state.lostConsent ? 'allowed' : 'off'}`,
    `lost applied   : ${state.lost ? `yes (contact ${state.contact})` : 'no'}`,
    `manager        : ${state.manager}`,
    `prompt denials : ${state.denials}`
  ];

  const COMMANDS = {
    help: () => printLines(helpText(), 'dim'),
    status: () => printLines(statusText(), 'ok'),
    consent: (args) => {
      const [channel, value] = args;
      const map = { screen: 'screenConsent', assist: 'assistEnabled', location: 'locationActive', lost: 'lostConsent' };
      if (!map[channel] || !['on', 'off'].includes(value)) { print('usage: consent <screen|assist|location|lost> <on|off>', 'err'); return; }
      const key = map[channel];
      if (state[key] === (value === 'on')) { print(`${channel} already ${value}.`, 'dim'); return; }
      if (channel === 'screen') ACTIONS[value === 'on' ? 'allow-screen' : 'revoke-screen']();
      else if (channel === 'assist') ACTIONS[value === 'on' ? 'assist-on' : 'assist-off']();
      else if (channel === 'location') ACTIONS[value === 'on' ? 'loc-on' : 'loc-off']();
      else ACTIONS[value === 'on' ? 'lost-consent-on' : 'lost-consent-off']();
      print(`${channel} consent ${value}`, 'ok');
    },
    share: (args) => {
      const [verb] = args;
      if (verb === 'start') {
        if (state.sharing) { print('session already live', 'dim'); return; }
        if (!state.screenConsent) { print('refused: the phone has not allowed screen sharing', 'err'); return; }
        print('opening simulated Android capture prompt…', 'dim');
        openCapture();
      } else if (verb === 'stop') {
        if (!state.sharing) { print('no live session', 'dim'); return; }
        ACTIONS['stop-share']();
        print('session stopped', 'ok');
      } else print('usage: share start|stop', 'err');
    },
    assist: (args) => {
      const map = { ring: 'assist-ring', app: 'assist-app', lock: 'assist-lock' };
      if (!map[args[0]]) { print('usage: assist ring|app|lock', 'err'); return; }
      if (!state.assistEnabled) { print('refused: phone has not enabled remote assistance', 'err'); return; }
      ACTIONS[map[args[0]]]();
      print(`assist ${args[0]} requested`, 'ok');
    },
    lost: (args) => {
      if (args[0] === 'mark') {
        if (!state.lostConsent) { print('refused: phone has not allowed lost-phone requests', 'err'); return; }
        ACTIONS['lost-mark']();
        print('phone marked lost', 'ok');
      } else if (args[0] === 'found') {
        ACTIONS['lost-found']();
        print('marked found', 'ok');
      } else print('usage: lost mark|found', 'err');
    },
    contact: (args) => {
      const value = args.join(' ').trim();
      if (!/^[+0-9 ()-]{3,30}$/.test(value)) { print('refused: digits, spaces, +, parentheses or hyphens only', 'err'); return; }
      state.contact = value;
      render();
      print(`contact set to ${value}`, 'ok');
    },
    manager: (args) => {
      const name = args.join(' ').trim().slice(0, 40);
      if (!name) { print('usage: manager <name>', 'err'); return; }
      state.manager = name;
      render();
      print(`manager set to ${name}`, 'ok');
    },
    metrics: () => printLines([
      `measured fps        : ${state.metrics.fps.toFixed(1)}`,
      `logical cores       : ${navigator.hardwareConcurrency || 'not exposed'}`,
      `device memory       : ${navigator.deviceMemory ? navigator.deviceMemory + ' GB' : 'not exposed'}`,
      `viewport            : ${window.innerWidth}x${window.innerHeight}`,
      `device pixel ratio  : ${window.devicePixelRatio}`,
      `page uptime         : ${ageText(now() - state.startedAt)}`,
      `outbound requests   : ${net.requests}`,
      `reduced motion      : ${prefs.reduceMotion ? 'on' : 'off'}`
    ], 'ok'),
    goto: (args) => {
      if (!SECTIONS[args[0]]) { print(`unknown section. try: ${Object.keys(SECTIONS).join(', ')}`, 'err'); return; }
      go(args[0]);
      print(`switched to ${args[0]}`, 'ok');
    },
    log: (args) => {
      if (args[0] === 'clear') { state.logs.elder = []; state.logs.owner = []; renderLogs(); renderFeed(); print('logs cleared', 'ok'); return; }
      const who = args[0] === 'owner' ? 'owner' : args[0] === 'elder' ? 'elder' : null;
      if (!who) { print('usage: log elder|owner | log clear', 'err'); return; }
      const entries = state.logs[who].slice(0, 12);
      if (!entries.length) { print('no entries', 'dim'); return; }
      printLines(entries.map((e) => `${timeFmt.format(new Date(e.t))}  ${e.text}`), 'dim');
    },
    reset: () => { print('reloading demo…', 'dim'); setTimeout(() => location.reload(), 250); }
  };

  const runCommand = (raw) => {
    const trimmed = raw.trim();
    if (!trimmed) return;
    print(`demo@console:~$ ${trimmed}`, 'cmd');
    history.unshift(trimmed);
    if (history.length > 50) history.pop();
    historyIndex = -1;
    const [name, ...args] = trimmed.split(/\s+/);
    const fn = COMMANDS[name.toLowerCase()];
    if (!fn) { print(`command not found: ${name}`, 'err'); print('type help for the list; nothing was executed.', 'dim'); return; }
    try { fn(args); } catch (err) { print(`error: ${err.message}`, 'err'); }
  };

  on($('term-form'), 'submit', (ev) => { ev.preventDefault(); runCommand(termInput.value); termInput.value = ''; });
  on(termInput, 'keydown', (ev) => {
    if (ev.key === 'ArrowUp') {
      ev.preventDefault();
      if (!history.length) return;
      historyIndex = Math.min(history.length - 1, historyIndex + 1);
      termInput.value = history[historyIndex];
    } else if (ev.key === 'ArrowDown') {
      ev.preventDefault();
      historyIndex = Math.max(-1, historyIndex - 1);
      termInput.value = historyIndex === -1 ? '' : history[historyIndex];
    }
  });
  document.querySelectorAll('.term-tab').forEach((tab) => {
    on(tab, 'click', () => {
      document.querySelectorAll('.term-tab').forEach((t) => { t.classList.remove('active'); t.setAttribute('aria-selected', 'false'); });
      tab.classList.add('active');
      tab.setAttribute('aria-selected', 'true');
      const isHelp = tab.dataset.tab === 'help';
      $('term-help').hidden = !isHelp;
      $('term-body').querySelector('.term-input-row').hidden = isHelp;
      if (!isHelp) termInput.focus();
    });
  });

  /* ───────────────────────────── system monitor ───────────────────────────── */

  const renderNetworkPanel = () => {
    const box = $('net-requests');
    if (box) box.textContent = String(net.requests);
  };

  const renderSystem = () => {
    $('sys-fps').textContent = prefs.reduceMotion || !prefs.background ? 'paused (reduced motion)' : `${state.metrics.fps.toFixed(0)} fps`;
    $('sys-dpr').textContent = window.devicePixelRatio;
    $('sys-cores').textContent = navigator.hardwareConcurrency || 'not exposed';
    $('sys-mem').textContent = navigator.deviceMemory ? `${navigator.deviceMemory} GB` : 'not exposed';
    const heap = performance.memory ? `${Math.round(performance.memory.usedJSHeapSize / 1048576)} MB` : 'not exposed';
    $('sys-heap').textContent = heap;
    $('sys-motion').textContent = prefs.reduceMotion ? 'reduced' : 'full motion';
    $('sys-uptime').textContent = ageText(now() - state.startedAt);
    $('sys-frames').textContent = String(state.frames);
    $('sys-paused').textContent = document.hidden ? 'yes' : 'no';
  };

  /* ───────────────────────────── settings + log tools ───────────────────────────── */

  on($('settings-manager'), 'input', (ev) => { state.manager = ev.target.value.slice(0, 40) || 'Anita'; $('manager-echo').textContent = state.manager; $('owner-family').textContent = `${state.manager}'s phone`; renderNotifs(); });
  on($('settings-contact'), 'input', (ev) => { state.contact = ev.target.value.slice(0, 30); renderNotifs(); });
  on($('settings-motion'), 'change', (ev) => {
    prefs.reduceMotion = ev.target.checked;
    document.body.classList.toggle('reduce-motion', prefs.reduceMotion);
    if (prefs.reduceMotion) stopAmbient(); else startAmbient();
    renderSystem();
  });
  on($('settings-typing'), 'change', (ev) => { prefs.typing = ev.target.checked; });
  on($('settings-bg'), 'change', (ev) => {
    prefs.background = ev.target.checked;
    document.body.classList.toggle('no-bg', !prefs.background);
    if (prefs.background) startAmbient(); else { stopAmbient(); drawStill(); }
    renderSystem();
  });

  on($('export-log'), 'click', () => {
    const payload = {
      exportedAt: new Date().toISOString(),
      note: 'Family Helper demo logs. Simulated events from demo/app.js; no device data.',
      manager: state.manager,
      contact: state.contact,
      elder: state.logs.elder,
      owner: state.logs.owner
    };
    const blob = new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url; a.download = 'family-helper-demo-log.json';
    document.body.appendChild(a); a.click(); a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 2000);
    toast('Log downloaded.');
  });
  on($('clear-log'), 'click', () => { state.logs.elder = []; state.logs.owner = []; renderLogs(); renderFeed(); toast('Logs cleared.'); });

  /* ───────────────────────────── clocks ───────────────────────────── */

  const tickClock = () => {
    const short = clockFmt.format(new Date());
    const long = timeFmt.format(new Date());
    if ($('clock')) $('clock').textContent = long;
    if ($('elder-clock')) $('elder-clock').textContent = short;
    if ($('owner-clock')) $('owner-clock').textContent = short;
    if ($('foot-clock')) $('foot-clock').textContent = `local ${long}`;
    if ($('stat-uptime')) $('stat-uptime').textContent = ageText(now() - state.startedAt);
    if (state.section === 'system') renderSystem();
  };

  /* ───────────────────────────── init ───────────────────────────── */

  setupBackground();
  if (prefs.reduceMotion) {
    document.body.classList.add('reduce-motion');
    $('boot').classList.add('done');
  }
  log('elder', 'Demo console loaded. Nothing leaves this page.');
  log('owner', 'Owner dashboard idle; waiting for the phone user.');
  render();
  renderSpark();
  go('command');
  tickClock();
  setInterval(tickClock, 1000);

  if (prefs.reduceMotion) { startAmbient(); drawStill(); } else { runBoot(); }
  const netBox = $('net-requests');
  if (netBox) netBox.textContent = String(net.requests);

  // expose a tiny read-only surface for automated tests in this repo
  window.__fhDemo = Object.freeze({
    state,
    runCommand: (cmd) => runCommand(cmd),
    section: () => state.section,
    requests: () => net.requests
  });
})();
