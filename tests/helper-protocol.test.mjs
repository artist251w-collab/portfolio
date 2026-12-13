// Protocol-level checks using Node's AES-GCM implementation. These do not build or execute the native apps.
import test from 'node:test';
import assert from 'node:assert/strict';
import { createCipheriv, createDecipheriv, randomBytes } from 'node:crypto';

function seal(key, nonce, plaintext, aad) {
  const cipher = createCipheriv('aes-256-gcm', key, nonce);
  cipher.setAAD(Buffer.from(aad));
  return Buffer.concat([cipher.update(plaintext), cipher.final(), cipher.getAuthTag()]);
}
function open(key, nonce, packed, aad) {
  const decipher = createDecipheriv('aes-256-gcm', key, nonce);
  decipher.setAAD(Buffer.from(aad));
  decipher.setAuthTag(packed.subarray(-16));
  return Buffer.concat([decipher.update(packed.subarray(0, -16)), decipher.final()]);
}

test('AES-256-GCM matches a NIST known-answer vector', () => {
  const actual = seal(Buffer.alloc(32), Buffer.alloc(12), Buffer.alloc(16), '');
  assert.equal(actual.toString('hex'), 'cea7403d4d606b6e074ec5d3baf39d18d0d1c8a799996bf0265b98b5d48ab919');
});

test('stream and command encodings reject wrong session, document and tampering', () => {
  const key = randomBytes(32), nonce = randomBytes(12);
  const family = '0123456789abcdef0123456789abcdef';
  const session = '11111111-2222-4333-8444-555555555555';
  const plain = Buffer.from(JSON.stringify({type: 'open_url', url: 'https://example.com/'}));
  const aad = `${family}|command|${session}|document-id`;
  const packed = seal(key, nonce, plain, aad);
  assert.deepEqual(open(key, nonce, packed, aad), plain);
  for (const invalid of [`${family}|command|${session}|other-id`, `${family}|stream|${session}`, `${family}|command|different|document-id`]) {
    assert.throws(() => open(key, nonce, packed, invalid));
  }
  const modified = Buffer.from(packed); modified[0] ^= 1;
  assert.throws(() => open(key, nonce, modified, aad));
  assert.throws(() => open(randomBytes(32), nonce, packed, aad));
});

test('app-lock PIN verifier is encrypted and bound to one family', async () => {
  const { pbkdf2Sync } = await import('node:crypto');
  const family = '0123456789abcdef0123456789abcdef';
  const salt = Buffer.from('00112233445566778899aabbccddeeff', 'hex');
  const hash = pbkdf2Sync('123456', salt, 120000, 32, 'sha256');
  const payload = Buffer.from(JSON.stringify({ salt: salt.toString('base64'), hash: hash.toString('base64') }));
  const key = randomBytes(32), nonce = randomBytes(12);
  const aad = `${family}|app-lock-pin|v1`;
  const cipher = seal(key, nonce, payload, aad);
  const decoded = JSON.parse(open(key, nonce, cipher, aad));
  assert.deepEqual(Buffer.from(decoded.hash, 'base64'), hash);
  assert.throws(() => open(key, nonce, cipher, `different-family|app-lock-pin|v1`));
  assert.notDeepEqual(pbkdf2Sync('123457', salt, 120000, 32, 'sha256'), hash);
});

test('location and SOS envelopes bind ciphertext to family, document and data type', () => {
  const family = '0123456789abcdef0123456789abcdef';
  const id = 'abcdefghijklmnopqrst';
  const key = randomBytes(32), nonce = randomBytes(12);
  const payload = Buffer.from(JSON.stringify({latitude: 28.6, longitude: 77.2, battery: 50, fixTime: 1700000000000}));
  const aad = `${family}|location|${id}`;
  const sealed = seal(key, nonce, payload, aad);
  assert.deepEqual(open(key, nonce, sealed, aad), payload);
  assert.throws(() => open(key, nonce, sealed, `${family}|sos|${id}`));
  assert.throws(() => open(key, nonce, sealed, `${family}|location|different`));
  assert.throws(() => open(randomBytes(32), nonce, sealed, aad));
});
