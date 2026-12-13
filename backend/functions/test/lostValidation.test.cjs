const { test } = require('node:test');
const assert = require('node:assert/strict');
const { parseLostRequest, validLostConsent } = require('../lib/lostValidation');
test('lost requests require a bounded phone number and found clears it', () => {
  assert.deepEqual(parseLostRequest({ lost: true, contact: ' +1 (234) 555-0123 ' }), { lost: true, contact: '+1 (234) 555-0123' });
  assert.deepEqual(parseLostRequest({ lost: false, contact: 'ignored' }), { lost: false, contact: '' });
  for (const contact of ['', '++', '1\nHello', 'tel:123', '9'.repeat(31)]) assert.throws(() => parseLostRequest({ lost: true, contact }));
  assert.throws(() => parseLostRequest({ lost: 'true', contact: '123' }));
});
test('lost request requires explicit current phone consent and an epoch', () => {
  assert.equal(validLostConsent({ enabled: true, epoch: '11111111-2222-4333-8444-555555555555' }), true);
  for (const data of [null, {}, { enabled: false, epoch: '11111111-2222-4333-8444-555555555555' }, { enabled: true, epoch: '' }]) assert.equal(validLostConsent(data), false);
});
