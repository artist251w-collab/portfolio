// A regression guard, not a substitute for device or authorization tests.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
const dir = new URL('../android/lock/src/main/java/com/familyhelper/lock/', import.meta.url);
test('Phase 2 assist sources do not directly modify Phase 1 device-management restrictions', () => {
  const files = readdirSync(dir).filter(name => name.startsWith('Assist') && name.endsWith('.kt'));
  assert.ok(files.length >= 4);
  for (const file of files) {
    const source = readFileSync(new URL(file, dir), 'utf8');
    for (const forbidden of ['clearUserRestriction(', 'setUninstallBlocked(', 'setLockTaskPackages(', 'stopLockTask(', 'LockPolicy.maintenance(']) {
      assert.equal(source.includes(forbidden), false, `${file} must not call ${forbidden}`);
    }
  }
});

test('Phase 3 location and SOS sources do not directly modify managed-device restrictions or remote-assist policy', () => {
  const names = ['LocationData.kt', 'LocationShareService.kt', 'LocationSection.kt', 'LocateWorker.kt', 'Sos.kt'];
  for (const file of names) {
    const source = readFileSync(new URL(file, dir), 'utf8');
    for (const forbidden of ['clearUserRestriction(', 'setUninstallBlocked(', 'setLockTaskPackages(', 'stopLockTask(', 'LockPolicy.maintenance(', 'remoteAssistConsent']) {
      assert.equal(source.includes(forbidden), false, `${file} must not contain ${forbidden}`);
    }
  }
});


test('lost-phone extension does not directly alter device-management removal controls', () => {
  for (const file of ['LostPhone.kt', 'LostPhoneSection.kt']) {
    const source = readFileSync(new URL(file, dir), 'utf8');
    for (const forbidden of ['clearUserRestriction(', 'setUninstallBlocked(', 'setLockTaskPackages(', 'stopLockTask(', 'LockPolicy.maintenance(']) {
      assert.equal(source.includes(forbidden), false, `${file} must not contain ${forbidden}`);
    }
  }
});
