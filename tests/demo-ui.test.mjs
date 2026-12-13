// Logic-level test for the static demo page. Not a visual or browser test: jsdom only.
// If jsdom is unavailable the tests are skipped rather than failing the suite.
import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

let JSDOM = null;
let VirtualConsole = null;
try {
  ({ JSDOM, VirtualConsole } = await import('jsdom'));
} catch {
  // jsdom is a dev-only convenience; the demo itself has no dependencies.
}

const demoDir = new URL('../demo/', import.meta.url);
const html = readFileSync(new URL('index.html', demoDir), 'utf8').replace('<script src="app.js"></script>', '');
const appJs = readFileSync(new URL('app.js', demoDir), 'utf8');
const css = readFileSync(new URL('styles.css', demoDir), 'utf8');

const openWindows = [];
after(() => { openWindows.forEach((w) => { try { w.close(); } catch { /* already closed */ } }); });

function boot() {
  const errors = [];
  const vc = new VirtualConsole();
  vc.on('jsdomError', (e) => errors.push(e.message));
  vc.on('error', (...a) => errors.push(a.join(' ')));
  const dom = new JSDOM(html, { runScripts: 'outside-only', pretendToBeVisual: true, url: 'http://localhost/', virtualConsole: vc });
  const { window } = dom;
  window.HTMLCanvasElement.prototype.getContext = function getContext() {
    const noop = () => {};
    return new Proxy({}, {
      get: (t, k) => {
        if (k === 'createRadialGradient' || k === 'createLinearGradient') return () => ({ addColorStop: noop });
        if (k === 'measureText') return () => ({ width: 10 });
        if (k === 'canvas') return this;
        return typeof t[k] === 'function' ? t[k] : (t[k] !== undefined ? t[k] : noop);
      },
      set: (t, k, v) => { t[k] = v; return true; }
    });
  };
  window.eval(appJs);
  openWindows.push(window);
  return { window, document: window.document, demo: window.__fhDemo, errors };
}

const wait = (ms = 400) => new Promise((r) => setTimeout(r, ms));

test('demo page loads without errors and starts with every consent off', async (t) => {
  if (!JSDOM) return t.skip('jsdom not installed');
  const { demo, errors } = boot();
  await wait(500);
  assert.ok(demo, 'demo surface exposed');
  const s = demo.state;
  assert.equal(s.screenConsent, false);
  assert.equal(s.sharing, false);
  assert.equal(s.assistEnabled, false);
  assert.equal(s.locationActive, false);
  assert.equal(s.lostConsent, false);
  assert.deepEqual(errors, []);
});

test('terminal changes state only for real commands and refuses the rest', async (t) => {
  if (!JSDOM) return t.skip('jsdom not installed');
  const { demo, document } = boot();
  await wait(400);
  const s = demo.state;
  demo.runCommand('consent screen on');
  assert.equal(s.screenConsent, true);
  demo.runCommand('assist ring');
  assert.notEqual(s.lastAction, 'ring requested', 'assist must be refused before the phone enables it');
  demo.runCommand('consent assist on');
  demo.runCommand('assist ring');
  assert.equal(s.lastAction, 'ring requested');
  demo.runCommand('lost mark');
  assert.equal(s.lost, false, 'lost lock refused without phone consent');
  demo.runCommand('consent lost on');
  demo.runCommand('lost mark');
  assert.equal(s.lost, true);
  demo.runCommand('lost found');
  assert.equal(s.lost, false);
  demo.runCommand('not-a-command');
  const out = document.getElementById('terminal-output').textContent;
  assert.match(out, /command not found/);
  assert.match(out, /nothing was executed/);
});

test('screen capture starts only after the simulated Android prompt is approved', async (t) => {
  if (!JSDOM) return t.skip('jsdom not installed');
  const { demo, document } = boot();
  await wait(400);
  const s = demo.state;
  demo.runCommand('consent screen on');
  demo.runCommand('share start');
  assert.equal(s.sharing, false, 'no session before approval');
  assert.equal(document.getElementById('scrim').hidden, false, 'prompt shown');
  document.getElementById('dlg-cancel').click();
  assert.equal(s.sharing, false);
  assert.equal(s.denials, 1);
  demo.runCommand('share start');
  document.getElementById('dlg-start').click();
  assert.equal(s.sharing, true);
  assert.ok(document.querySelector('#elder-notifs [data-action="stop-share"]'), 'stop action visible on the phone');
  assert.match(document.getElementById('live-dot').className, /live/);
  document.querySelector('#elder-notifs [data-action="stop-share"]').click();
  assert.equal(s.sharing, false, 'phone stop ends the session');
});

test('the demo makes no network requests and says so', async (t) => {
  if (!JSDOM) return t.skip('jsdom not installed');
  const { demo, document } = boot();
  await wait(400);
  assert.equal(demo.requests(), 0);
  assert.equal(document.getElementById('net-requests').textContent, '0');
  const instrumented = appJs.split('instrumentation is best-effort')[1] || '';
  assert.equal(/fetch\(|XMLHttpRequest|WebSocket\s*\(|sendBeacon\(/.test(instrumented), false, 'no direct network calls after the self-monitoring shim');
});

test('the demo keeps the safety limits visible and never ships covert features', () => {
  assert.equal(/getUserMedia|getDisplayMedia|MediaRecorder|AudioContext|AudioWorklet/.test(appJs), false);
  assert.equal(/hidden icon|hide the app|keylog|keystroke capture feature/i.test(appJs) && !/no keylogging|No covert capture/.test(appJs), false);
  assert.match(html, /No covert capture/);
  assert.match(html, /never/);
  assert.match(html, /per session|every session/i);
  assert.match(css, /prefers-reduced-motion/);
  assert.match(html, /Skip intro/);
});
