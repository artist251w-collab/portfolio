const { test } = require('node:test');
const assert = require('node:assert/strict');
const { validScreenSessionRequest, screenConsentActive, validScreenFrame, canEndScreenSession } = require('../lib/screenValidation');

const epoch = '11111111-2222-4333-8444-555555555555';
const sessionId = 'aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee';

test('session requests require a UUID session and consent epoch', () => {
  assert.deepEqual(validScreenSessionRequest({ sessionId, epoch }), { sessionId, epoch });
  assert.throws(() => validScreenSessionRequest({ sessionId: 'session', epoch }));
  assert.throws(() => validScreenSessionRequest({ sessionId, epoch: 'no-consent' }));
  assert.throws(() => validScreenSessionRequest(null));
});

test('consent must be enabled and match the epoch issued on the phone', () => {
  assert.equal(screenConsentActive({ enabled: true, epoch }, epoch), true);
  assert.equal(screenConsentActive({ enabled: false, epoch }, epoch), false);
  assert.equal(screenConsentActive({ enabled: true, epoch: '22222222-2222-4333-8444-555555555555' }, epoch), false);
  assert.equal(screenConsentActive(undefined, epoch), false);
});

test('frames must belong to the requested session with base64 AES-GCM fields', () => {
  const nonce = Buffer.alloc(12).toString('base64');
  const ciphertext = Buffer.alloc(64).toString('base64');
  assert.equal(validScreenFrame({ sessionId, nonce, ciphertext }, { familyId: 'f'.repeat(32), sessionId }), true);
  assert.equal(validScreenFrame({ sessionId: 'other', nonce, ciphertext }, { familyId: 'f'.repeat(32), sessionId }), false);
  assert.equal(validScreenFrame({ sessionId, nonce: 'not base64', ciphertext }, { familyId: 'f'.repeat(32), sessionId }), false);
  assert.equal(validScreenFrame({ sessionId, nonce, ciphertext: 'x'.repeat(400001) }, { familyId: 'f'.repeat(32), sessionId }), false);
});

test('only a paired family member can end a live session', () => {
  const family = { ownerUid: 'owner', elderUid: 'elder' };
  const live = { active: true };
  assert.equal(canEndScreenSession('owner', family, live, 'owner'), true);
  assert.equal(canEndScreenSession('elder', family, live, 'elder'), true);
  assert.equal(canEndScreenSession('stranger', family, live, 'owner'), false);
  assert.equal(canEndScreenSession('owner', family, live, 'elder'), false);
  assert.equal(canEndScreenSession('owner', family, { active: false }, 'owner'), false);
});
