// Source-level guard for the screen-sharing slice: view-only, consent-gated, visibly stoppable.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const lock = new URL('../android/lock/src/main/java/com/familyhelper/lock/', import.meta.url);
const owner = new URL('../android/owner/src/main/java/com/familyhelper/owner/', import.meta.url);
const read = (base, file) => readFileSync(new URL(file, base), 'utf8');

test('elder screen sharing never injects input, never records the microphone or camera', () => {
  for (const file of ['ScreenShare.kt', 'ScreenShareSection.kt', 'ScreenShareSender.kt']) {
    const source = read(lock, file);
    for (const forbidden of [
      'dispatchGesture', 'AccessibilityNodeInfo', 'performAction(', 'injectInputEvent',
      'AudioRecord', 'MediaRecorder', 'CameraManager', 'setComponentEnabledSetting',
      'clearUserRestriction(', 'setUninstallBlocked(', 'setLockTaskPackages(', 'stopLockTask(', 'LockPolicy.maintenance(',
    ]) {
      assert.equal(source.includes(forbidden), false, `${file} must not contain ${forbidden}`);
    }
  }
});

test('sharing requires the Android projection approval result and a local consent epoch', () => {
  const service = read(lock, 'ScreenShare.kt');
  assert.ok(service.includes('createScreenCaptureIntent') === false || service.includes('getMediaProjection(code, data)'));
  assert.ok(service.includes('require(code == Activity.RESULT_OK && data != null)'));
  assert.ok(service.includes('require(ScreenShare.enabled(this))'));
  const section = read(lock, 'ScreenShareSection.kt');
  assert.ok(section.includes('createScreenCaptureIntent()'), 'the system dialog must be requested, never simulated');
  for (const forbidden of ['AppOpsManager', 'setAllowed', 'MediaProjectionManager.createScreenCaptureIntent(0']) {
    assert.equal(section.includes(forbidden), false);
  }
});

test('the sharing notification is ongoing, warns the user, and offers a stop action', () => {
  const service = read(lock, 'ScreenShare.kt');
  assert.ok(service.includes('setOngoing(true)'));
  assert.ok(service.includes('addAction(0, "Stop sharing"'));
  assert.ok(service.includes('ScreenShare.STOP'));
  assert.ok(service.includes('MAX_SESSION_MS'));
});

test('owner viewer is read-only and cannot start capture or send input', () => {
  const viewer = read(owner, 'OwnerScreenSection.kt');
  for (const forbidden of ['MediaProjection', 'createScreenCaptureIntent', 'dispatchGesture', 'performAction(', 'AccessibilityNodeInfo', 'addOnCompleteListener { dispatch']) {
    assert.equal(viewer.includes(forbidden), false, `OwnerScreenSection must not contain ${forbidden}`);
  }
  assert.ok(viewer.includes('endScreenSession'), 'the owner may only end a session');
});
