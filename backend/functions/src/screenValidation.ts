/** Pure validation for the consent-first screen-sharing callables; no Firebase access here. */
export type ScreenSessionState = 'live' | 'ended';

export function validScreenSessionRequest(input: unknown): { sessionId: string; epoch: string } {
  if (!input || typeof input !== 'object') throw new Error('Invalid screen-sharing request.');
  const data = input as Record<string, unknown>;
  if (typeof data.sessionId !== 'string' || !/^[a-f0-9-]{36}$/.test(data.sessionId)) throw new Error('Invalid session ID.');
  if (typeof data.epoch !== 'string' || !/^[a-f0-9-]{36}$/.test(data.epoch)) throw new Error('Invalid consent epoch.');
  return { sessionId: data.sessionId, epoch: data.epoch };
}

/** Both checks are required: an enabled consent flag and the epoch the phone issued for this run. */
export function screenConsentActive(consent: unknown, epoch: string): boolean {
  if (!consent || typeof consent !== 'object') return false;
  const state = consent as Record<string, unknown>;
  return state.enabled === true && typeof state.epoch === 'string' && state.epoch === epoch && /^[a-f0-9-]{36}$/.test(epoch);
}

export function validScreenFrame(
  frame: unknown,
  expected: { familyId: string; sessionId: string }
): boolean {
  if (!frame || typeof frame !== 'object') return false;
  const data = frame as Record<string, unknown>;
  if (data.sessionId !== expected.sessionId) return false;
  if (typeof data.nonce !== 'string' || data.nonce.length > 32) return false;
  if (typeof data.ciphertext !== 'string' || data.ciphertext.length > 400000) return false;
  return /^[a-zA-Z0-9+/]+={0,2}$/.test(data.nonce) && /^[a-zA-Z0-9+/]+={0,2}$/.test(data.ciphertext);
}

/** Only the paired owner may open or close a viewing session; the phone signs a consent epoch first. */
export function canEndScreenSession(
  uid: string,
  family: unknown,
  session: unknown,
  viewer: 'owner' | 'elder'
): boolean {
  if (!uid || !family || typeof family !== 'object') return false;
  const f = family as Record<string, unknown>;
  if (!session || typeof session !== 'object') return false;
  const s = session as Record<string, unknown>;
  if (viewer === 'owner' && f.ownerUid !== uid) return false;
  if (viewer === 'elder' && f.elderUid !== uid) return false;
  return s.active === true || s.state === 'live';
}
