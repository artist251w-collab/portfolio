export type AssistKind = 'open_app' | 'open_link' | 'ring' | 'lock' | 'unlock';
export interface AssistPayload { kind: AssistKind; appId?: string; url?: string }
export function validateAssistPayload(input: unknown): AssistPayload {
  if (!input || typeof input !== 'object') throw new Error('Invalid request.');
  const data = input as Record<string, unknown>;
  const kind = data.kind;
  if (typeof kind !== 'string' || !['open_app', 'open_link', 'ring', 'lock', 'unlock'].includes(kind)) throw new Error('Invalid action.');
  const payload: AssistPayload = { kind: kind as AssistKind };
  if (kind === 'open_app' || kind === 'open_link') {
    const appId = data.appId;
    if (typeof appId !== 'string' || appId.length > 259 || !/^(phone|whatsapp|youtube|camera|gallery|messages|pkg:[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z0-9_]+)+)$/.test(appId)) throw new Error('Choose an approved app.');
    payload.appId = appId;
  }
  if (kind === 'open_link') {
    if (typeof data.url !== 'string' || data.url.length > 2048) throw new Error('Invalid link.');
    try {
      const parsed = new URL(data.url);
      if (!['http:', 'https:'].includes(parsed.protocol) || parsed.username || parsed.password || !parsed.hostname || parsed.toString().length > 2048) throw new Error('Invalid link.');
      payload.url = parsed.toString();
    } catch { throw new Error('Only HTTP or HTTPS links without credentials are supported.'); }
  }
  return payload;
}
export function appIsApproved(payload: AssistPayload, policy: unknown): boolean {
  if (payload.kind !== 'open_app' && payload.kind !== 'open_link') return true;
  return Array.isArray(policy) && (payload.appId === 'phone' || policy.includes(payload.appId));
}

/** Caller identity is supplied by Firebase Auth; family is read by the server transaction. */
export function authorizeAssistOwner(uid: string, family: unknown): 'ok' | 'not_owner' | 'not_paired' {
  if (!uid || !family || typeof family !== 'object' || (family as Record<string, unknown>).ownerUid !== uid) return 'not_owner';
  const elder = (family as Record<string, unknown>).elderUid;
  if (typeof elder !== 'string' || !elder || elder === uid) return 'not_paired';
  return 'ok';
}

export function validEncryptedLocationEnvelope(pingId: unknown, nonce: unknown, ciphertext: unknown, epoch: unknown): boolean {
  if (typeof pingId !== 'string' || !/^[a-zA-Z0-9]{20}$/.test(pingId) || typeof epoch !== 'string' || !/^[a-f0-9-]{36}$/.test(epoch)) return false;
  if (typeof nonce !== 'string' || typeof ciphertext !== 'string' || nonce.length > 32 || ciphertext.length > 4096) return false;
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(nonce) || !/^[A-Za-z0-9+/]+={0,2}$/.test(ciphertext)) return false;
  return Buffer.from(nonce, 'base64').length === 12 && Buffer.from(ciphertext, 'base64').length >= 16;
}
