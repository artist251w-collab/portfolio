const { test } = require('node:test');
const assert = require('node:assert/strict');
const { validateAssistPayload, appIsApproved, authorizeAssistOwner, validEncryptedLocationEnvelope } = require('../lib/assistValidation');

test('accepts only supported actions and approved app identifiers', () => {
  const payload = validateAssistPayload({kind: 'open_app', appId: 'youtube'});
  assert.equal(appIsApproved(payload, ['youtube']), true);
  assert.equal(appIsApproved(payload, ['whatsapp']), false);
  assert.equal(appIsApproved(validateAssistPayload({kind: 'open_app', appId: 'phone'}), []), true);
  assert.throws(() => validateAssistPayload({kind: 'remove_protection'}));
  assert.throws(() => validateAssistPayload({kind: 'open_app', appId: 'pkg:com..bad'}));
});
test('links only permit HTTP/S without credentials', () => {
  assert.equal(validateAssistPayload({kind: 'open_link', appId: 'youtube', url: 'https://youtube.com/watch?v=123'}).url, 'https://youtube.com/watch?v=123');
  for (const url of ['intent://x', 'file:///etc/passwd', 'https://user:password@example.com', 'https://', 'x'.repeat(3000)]) {
    assert.throws(() => validateAssistPayload({kind: 'open_link', appId: 'youtube', url}));
  }
});

test('only the owner of a family with a different paired elder may request assistance', () => {
  const family = { ownerUid: 'owner', elderUid: 'elder' };
  assert.equal(authorizeAssistOwner('owner', family), 'ok');
  assert.equal(authorizeAssistOwner('stranger', family), 'not_owner');
  assert.equal(authorizeAssistOwner('elder', family), 'not_owner');
  assert.equal(authorizeAssistOwner('owner', { ownerUid: 'owner', elderUid: null }), 'not_paired');
  assert.equal(authorizeAssistOwner('owner', { ownerUid: 'owner', elderUid: 'owner' }), 'not_paired');
  assert.equal(authorizeAssistOwner('', family), 'not_owner');
});

test('location envelopes require opaque bounded AES-GCM fields and a consent epoch', () => {
  const id = 'a'.repeat(20), nonce = Buffer.alloc(12).toString('base64'), cipher = Buffer.alloc(32).toString('base64'), epoch = '11111111-2222-4333-8444-555555555555';
  assert.equal(validEncryptedLocationEnvelope(id, nonce, cipher, epoch), true);
  assert.equal(validEncryptedLocationEnvelope(id, 'not-a-nonce', cipher, epoch), false);
  assert.equal(validEncryptedLocationEnvelope(id, nonce, 'lat=12.3', epoch), false);
  assert.equal(validEncryptedLocationEnvelope(id, nonce, cipher, 'no-consent'), false);
});
