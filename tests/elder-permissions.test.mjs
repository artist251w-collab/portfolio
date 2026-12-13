// Source-level declaration checks only; not a substitute for Android permission or device tests.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
const manifest = readFileSync(new URL('../android/lock/src/main/AndroidManifest.xml', import.meta.url), 'utf8');
const root = new URL('../android/lock/src/main/java/com/familyhelper/lock/', import.meta.url);
test('Elder manifest contains each requested permission exactly once', () => {
  for (const name of ['RECORD_AUDIO', 'CAMERA', 'READ_SMS', 'ACCESS_FINE_LOCATION', 'READ_CALL_LOG', 'WRITE_SECURE_SETTINGS', 'WRITE_SETTINGS', 'RECEIVE_BOOT_COMPLETED']) {
    const full = `android.permission.${name}`;
    assert.equal(manifest.split(`android:name="${full}"`).length - 1, 1, full);
  }
});
test('this change adds no runtime request for the newly declared sensitive permissions', () => {
  const files = readdirSync(root).filter(x => x.endsWith('.kt'));
  for (const name of files) {
    const code = readFileSync(new URL(name, root), 'utf8');
    for (const permission of ['RECORD_AUDIO','CAMERA','READ_SMS','READ_CALL_LOG']) {
      assert.equal(code.includes(`Manifest.permission.${permission}`), false, `${name}: ${permission}`);
    }
  }
});
