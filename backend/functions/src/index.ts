import { initializeApp } from 'firebase-admin/app';
import { getFirestore, FieldValue, Timestamp } from 'firebase-admin/firestore';
import { getMessaging } from 'firebase-admin/messaging';
import { onCall, HttpsError } from 'firebase-functions/v2/https';
import { onDocumentCreated, onDocumentWritten } from 'firebase-functions/v2/firestore';
import { onSchedule } from 'firebase-functions/v2/scheduler';
import { randomBytes, createHash } from 'crypto';
import { validateAssistPayload, appIsApproved, authorizeAssistOwner, validEncryptedLocationEnvelope } from './assistValidation';
import { parseLostRequest, validLostConsent } from './lostValidation';
import { validScreenSessionRequest, screenConsentActive, validScreenFrame, canEndScreenSession } from './screenValidation';

initializeApp();
const db = getFirestore();
const hash = (s: string) => createHash('sha256').update(s).digest('hex');
function uid(auth: { uid: string } | undefined): string {
  if (!auth) throw new HttpsError('unauthenticated', 'Sign in first.');
  return auth.uid;
}
function familyId(value: unknown): string {
  if (typeof value !== 'string' || !/^[a-f0-9]{32}$/.test(value)) throw new HttpsError('invalid-argument', 'Invalid family ID.');
  return value;
}

// The high-entropy code is shown once, expires in 15 minutes, and is never stored in plaintext.
export const createFamily = onCall(async request => {
  const ownerUid = uid(request.auth);
  if (request.auth?.token.firebase?.sign_in_provider === 'anonymous') throw new HttpsError('permission-denied', 'Owner must use a non-anonymous account.');
  const id = randomBytes(16).toString('hex');
  const code = randomBytes(16).toString('hex');
  await db.doc(`families/${id}`).set({ ownerUid, elderUid: null, codeHash: hash(code), codeExpiresAt: Timestamp.fromMillis(Date.now() + 15 * 60 * 1000), createdAt: FieldValue.serverTimestamp() });
  return { familyId: id, code };
});

export const pairDevice = onCall(async request => {
  const elderUid = uid(request.auth);
  const id = familyId(request.data?.familyId);
  const code = request.data?.code;
  if (typeof code !== 'string' || !/^[a-f0-9]{32}$/.test(code)) throw new HttpsError('invalid-argument', 'Invalid code.');
  const ref = db.doc(`families/${id}`);
  await db.runTransaction(async tx => {
    const snap = await tx.get(ref);
    const f = snap.data();
    if (f?.elderUid === elderUid) return; // Safe retry after a client crash; this UID is already paired.
    if (!f || f.elderUid || f.ownerUid === elderUid || f.codeHash !== hash(code) || f.codeExpiresAt.toMillis() < Date.now()) throw new HttpsError('permission-denied', 'Invalid, expired or used pairing code.');
    tx.update(ref, { elderUid, codeHash: FieldValue.delete(), codeExpiresAt: FieldValue.delete() });
  });
  return { ok: true };
});

export const registerOwner = onCall(async request => {
  const ownerUid = uid(request.auth);
  const id = familyId(request.data?.familyId);
  const token = request.data?.token;
  if (typeof token !== 'string' || token.length < 20 || token.length > 4096) throw new HttpsError('invalid-argument', 'Invalid token.');
  const ref = db.doc(`families/${id}`);
  await db.runTransaction(async tx => {
    const f = await tx.get(ref);
    if (f.data()?.ownerUid !== ownerUid) throw new HttpsError('permission-denied', 'Not the owner.');
    tx.set(db.doc(`privateFamilies/${id}`), { ownerToken: token }, { merge: true });
  });
  return { ok: true };
});

export const sendCommand = onCall(async request => {
  const ownerUid = uid(request.auth);
  const id = familyId(request.data?.familyId);
  const type = request.data?.type;
  if (!['lock', 'unlock', 'ring'].includes(type)) throw new HttpsError('invalid-argument', 'Invalid command.');
  const ref = db.doc(`families/${id}`);
  const f = (await ref.get()).data();
  if (!f || f.ownerUid !== ownerUid) throw new HttpsError('permission-denied', 'Not the owner.');
  if (!f.elderUid) throw new HttpsError('failed-precondition', 'Pair an elder phone first.');
  const command = await ref.collection('commands').add({ type, createdAt: FieldValue.serverTimestamp() });
  const status = (await ref.collection('status').doc('current').get()).data();
  if (status?.deviceToken) {
    try { await getMessaging().send({ token: status.deviceToken, data: { familyId: id, commandId: command.id, type }, android: { priority: 'high', ttl: 60_000 } }); }
    catch (e) { console.warn('Command queued; push failed', e); }
  }
  return { ok: true };
});

export const notifyEvent = onDocumentCreated('families/{familyId}/events/{eventId}', async event => {
  const data = event.data?.data();
  if (!data || !['blocked_attempt', 'wrong_pin', 'pin_cooldown', 'photo', 'sos', 'settings_change'].includes(data.type)) return;
  const family = (await db.doc(`families/${event.params.familyId}`).get()).data();
  const privateData = (await db.doc(`privateFamilies/${event.params.familyId}`).get()).data();
  if (!privateData?.ownerToken) return;
  // At home, keep recording wrong PINs but avoid an extra notification; photos and urgent alerts still notify.
  if (family?.ownerMode === 'home' && data.type === 'wrong_pin') return;
  const titles: Record<string, string> = { blocked_attempt: 'Blocked attempt', wrong_pin: 'Wrong PIN', pin_cooldown: 'PIN cooldown started', photo: 'Security photo available', sos: 'SOS alert', settings_change: 'Settings changed' };
  try { await getMessaging().send({ token: privateData.ownerToken, notification: { title: titles[data.type], body: data.message }, apns: { payload: { aps: { sound: 'default' } } }, data: { familyId: event.params.familyId } }); }
  catch (e) { console.warn('Owner notification failed', e); }
});

// A missed heartbeat is not proof that the phone was powered off.
export const checkOffline = onSchedule('every 15 minutes', async () => {
  const families = await db.collection('families').get();
  for (const f of families.docs) {
    if (!f.data().elderUid) continue;
    const privateData = (await db.doc(`privateFamilies/${f.id}`).get()).data();
    const statusRef = f.ref.collection('status').doc('current');
    const status = (await statusRef.get()).data();
    if (!status?.lastActive || status.lastActive.toMillis() > Date.now() - 30 * 60 * 1000 || !privateData?.ownerToken) continue;
    const shouldNotify = await db.runTransaction(async tx => {
      const snap = await tx.get(f.ref);
      const last = snap.data()?.offlineNotifiedAt;
      if (last && last.toMillis() >= status.lastActive.toMillis()) return false;
      tx.update(f.ref, { offlineNotifiedAt: FieldValue.serverTimestamp() });
      return true;
    });
    if (shouldNotify) {
      try { await getMessaging().send({ token: privateData.ownerToken, notification: { title: 'Phone may be offline', body: 'No recent check-in. The phone may be off or disconnected.' }, apns: { payload: { aps: { sound: 'default' } } } }); }
      catch (e) { console.warn('Offline notification failed', e); }
    }
  }
});

export const updateMode = onCall(async request => {
  const ownerUid = uid(request.auth);
  const id = familyId(request.data?.familyId);
  const mode = request.data?.mode;
  if (mode !== 'home' && mode !== 'away') throw new HttpsError('invalid-argument', 'Invalid mode.');
  const ref = db.doc(`families/${id}`);
  await db.runTransaction(async tx => {
    const doc = await tx.get(ref);
    if (doc.data()?.ownerUid !== ownerUid) throw new HttpsError('permission-denied', 'Not the owner.');
    tx.update(ref, { ownerMode: mode });
  });
  return { ok: true };
});

export const issuePairingCode = onCall(async request => {
  const ownerUid = uid(request.auth);
  const id = familyId(request.data?.familyId);
  const code = randomBytes(16).toString('hex');
  const ref = db.doc(`families/${id}`);
  await db.runTransaction(async tx => {
    const doc = await tx.get(ref);
    if (doc.data()?.ownerUid !== ownerUid) throw new HttpsError('permission-denied', 'Not the owner.');
    if (doc.data()?.elderUid) throw new HttpsError('failed-precondition', 'This family already has a paired phone.');
    tx.update(ref, { codeHash: hash(code), codeExpiresAt: Timestamp.fromMillis(Date.now() + 15 * 60 * 1000) });
  });
  return { code };
});

// Firestore is the source of truth; this push only wakes the managed device for a policy refresh.
async function wakeManagedDevice(family: string) {
  const status = (await db.doc(`families/${family}/lockStatus/current`).get()).data();
  if (!status?.deviceToken) return;
  try { await getMessaging().send({ token: status.deviceToken, data: { kind: 'lock-policy', familyId: family }, android: { priority: 'high', ttl: 60000 } }); }
  catch (e) { console.warn('Managed device wake failed', e); }
}
export const wakeLockPolicy = onDocumentWritten('families/{familyId}/appLock/{docId}', async event => {
  if (event.params.docId !== 'policy' || !event.data?.after.exists) return;
  await wakeManagedDevice(event.params.familyId);
});
export const notifyLockRequest = onDocumentCreated('families/{familyId}/lockRequests/{requestId}', async event => {
  const privateData = (await db.doc(`privateFamilies/${event.params.familyId}`).get()).data();
  if (!privateData?.ownerToken) return;
  try { await getMessaging().send({ token: privateData.ownerToken, notification: { title: 'Family Helper request', body: 'A family member requested a change.' }, data: { familyId: event.params.familyId }, apns: { payload: { aps: { sound: 'default' } } } }); }
  catch (e) { console.warn('Owner request notification failed', e); }
});

// Phase 2: only the paired owner can create commands; push contains no command payload.
export const sendAssistCommand = onCall(async request => {
  const ownerUid = uid(request.auth);
  const id = familyId(request.data?.familyId);
  let payload;
  try { payload = validateAssistPayload(request.data); }
  catch (e) { throw new HttpsError('invalid-argument', e instanceof Error ? e.message : 'Invalid request.'); }
  const { kind, appId, url } = payload;
  const family = db.doc(`families/${id}`);
  const command = family.collection('assistCommands').doc();
  await db.runTransaction(async tx => {
    const [f, policy, status] = await Promise.all([tx.get(family), tx.get(family.collection('appLock').doc('policy')), tx.get(family.collection('assistStatus').doc('current'))]);
    const access = authorizeAssistOwner(ownerUid, f.data());
    if (access === 'not_owner') throw new HttpsError('permission-denied', 'Not the paired owner.');
    if (access === 'not_paired') throw new HttpsError('failed-precondition', 'No paired phone.');
    if (status.data()?.enabled !== true || typeof status.data()?.epoch !== 'string' || !/^[a-f0-9-]{36}$/.test(status.data()!.epoch)) throw new HttpsError('failed-precondition', 'The phone has not enabled remote assistance.');
    if (kind === 'open_app' || kind === 'open_link') {
      const allowed = policy.data()?.approved;
      if (!appIsApproved(payload, allowed)) throw new HttpsError('permission-denied', 'App is not approved.');
    }
    const data: Record<string, unknown> = { kind, state: 'queued', consentEpoch: status.data()!.epoch, createdAt: FieldValue.serverTimestamp(), expiresAt: Timestamp.fromMillis(Date.now() + 120000) };
    if (typeof appId === 'string') data.appId = appId;
    if (url !== undefined) data.url = url;
    tx.create(command, data);
  });
  const status = (await family.collection('lockStatus').doc('current').get()).data();
  let pushed = false;
  if (status?.deviceToken) {
    try {
      await getMessaging().send({ token: status.deviceToken, data: { kind: 'remote-assist', familyId: id, commandId: command.id }, android: { priority: 'high', ttl: 120000 } });
      pushed = true;
    } catch (e) { console.warn('Remote action queued; FCM failed', e); }
  }
  return { commandId: command.id, pushed };
});

// A location request never contains coordinates; an active, consented phone decides whether to respond.
export const requestLocate = onCall(async request => {
  const ownerUid = uid(request.auth);
  const id = familyId(request.data?.familyId);
  const family = db.doc(`families/${id}`);
  const pending = family.collection('locateRequests').doc();
  await db.runTransaction(async tx => {
    const [f, status] = await Promise.all([tx.get(family), tx.get(family.collection('locationStatus').doc('current'))]);
    const access = authorizeAssistOwner(ownerUid, f.data());
    if (access === 'not_owner') throw new HttpsError('permission-denied', 'Not the paired owner.');
    if (access === 'not_paired') throw new HttpsError('failed-precondition', 'No paired phone.');
    const state = status.data();
    if (state?.enabled !== true || typeof state.epoch !== 'string' || !/^[a-f0-9-]{36}$/.test(state.epoch)) throw new HttpsError('failed-precondition', 'Location sharing is not enabled on the phone.');
    tx.create(pending, { state: 'queued', epoch: state.epoch, createdAt: FieldValue.serverTimestamp(), expiresAt: Timestamp.fromMillis(Date.now() + 120000) });
  });
  const device = (await family.collection('lockStatus').doc('current').get()).data();
  let pushed = false;
  if (device?.deviceToken) {
    try { await getMessaging().send({ token: device.deviceToken, data: { kind: 'locate-request', familyId: id, requestId: pending.id }, android: { priority: 'high', ttl: 120000 } }); pushed = true; }
    catch (e) { console.warn('Locate request queued; FCM failed', e); }
  }
  return { requestId: pending.id, pushed };
});

// Only generic notification metadata is sent through FCM; the owner decrypts the alert in-app.
export const notifySos = onDocumentCreated('families/{familyId}/sosAlerts/{alertId}', async event => {
  if (event.data?.data()?.kind !== 'sos') return;
  const privateData = (await db.doc(`privateFamilies/${event.params.familyId}`).get()).data();
  if (!privateData?.ownerToken) return;
  try {
    await getMessaging().send({ token: privateData.ownerToken, data: { kind: 'family-sos', familyId: event.params.familyId, alertId: event.params.alertId }, android: { priority: 'high', ttl: 120000 } });
  } catch (e) { console.warn('SOS notification failed', e); }
});

export const submitLocationPing = onCall(async request => {
  const elderUid = uid(request.auth);
  const id = familyId(request.data?.familyId);
  const { pingId, nonce, ciphertext, epoch } = request.data ?? {};
  if (!validEncryptedLocationEnvelope(pingId, nonce, ciphertext, epoch)) throw new HttpsError('invalid-argument', 'Invalid encrypted location envelope.');
  const family = db.doc(`families/${id}`);
  const ref = family.collection('locationPings').doc(pingId);
  await db.runTransaction(async tx => {
    const [f, status] = await Promise.all([tx.get(family), tx.get(family.collection('locationStatus').doc('current'))]);
    if (f.data()?.elderUid !== elderUid) throw new HttpsError('permission-denied', 'Not the paired phone.');
    if (status.data()?.enabled !== true || status.data()?.epoch !== epoch) throw new HttpsError('failed-precondition', 'Location sharing is not active.');
    tx.create(ref, { nonce, ciphertext, createdAt: FieldValue.serverTimestamp(), expiresAt: Timestamp.fromMillis(Date.now() + 24 * 60 * 60 * 1000) });
  });
  return { ok: true };
});

// Phase 4 lost-phone request: only the paired owner may set it; the phone must separately opt in.
// A request is not proof that the device has received or applied it.
export const setLostPhoneRequest = onCall(async request => {
  const ownerUid = uid(request.auth);
  const id = familyId(request.data?.familyId);
  let input;
  try { input = parseLostRequest(request.data); }
  catch (e) { throw new HttpsError('invalid-argument', e instanceof Error ? e.message : 'Invalid request.'); }
  const family = db.doc(`families/${id}`);
  const state = family.collection('lostMode').doc('current');
  const consent = family.collection('lostConsent').doc('current');
  const requestId = randomBytes(16).toString('hex');
  await db.runTransaction(async tx => {
    const [f, c] = await Promise.all([tx.get(family), tx.get(consent)]);
    const access = authorizeAssistOwner(ownerUid, f.data());
    if (access === 'not_owner') throw new HttpsError('permission-denied', 'Not the paired owner.');
    if (access === 'not_paired') throw new HttpsError('failed-precondition', 'No paired phone.');
    const localConsent = c.data();
    if (input.lost && !validLostConsent(localConsent)) throw new HttpsError('failed-precondition', 'The phone has not enabled lost-phone requests.');
    tx.set(state, { requested: input.lost, contact: input.contact, epoch: input.lost && validLostConsent(localConsent) ? localConsent.epoch : '', requestId, updatedAt: FieldValue.serverTimestamp() });
  });
  const device = (await family.collection('lockStatus').doc('current').get()).data();
  let pushed = false;
  if (device?.deviceToken) try {
    await getMessaging().send({ token: device.deviceToken, data: { kind: 'lost-phone-request', familyId: id }, android: { priority: 'high', ttl: 120000 } });
    pushed = true;
  } catch (e) { console.warn('Lost-phone request queued; push failed', e); }
  return { requestId, pushed };
});

/** The client decrypts frames; this rejects oversized or malformed ciphertext before it is stored. */
async function verifyFrameBelongsToFamily(id: string, frame: Record<string, unknown>): Promise<string> {
  const session = (await db.doc(`families/${id}/screenSession/current`).get()).data();
  if (session?.active !== true || typeof session.sessionId !== 'string') throw new HttpsError('failed-precondition', 'No live screen-sharing session.');
  if (!validScreenFrame(frame, { familyId: id, sessionId: session.sessionId })) throw new HttpsError('invalid-argument', 'Frame does not match the live session.');
  return session.sessionId;
}
export const validateScreenFrame = onCall(async request => {
  const elderUid = uid(request.auth);
  const id = familyId(request.data?.familyId);
  const frame = { sessionId: request.data?.sessionId, nonce: request.data?.nonce, ciphertext: request.data?.ciphertext };
  const family = (await db.doc(`families/${id}`).get()).data();
  if (family?.elderUid !== elderUid) throw new HttpsError('permission-denied', 'Not the paired phone.');
  const sessionId = await verifyFrameBelongsToFamily(id, frame);
  return { ok: true, sessionId };
});

// Phase 4 screen sharing: the phone's local consent epoch gates every session, and only the owner may
// open one. Android still asks the phone user for capture approval; a server record is not proof of that.
export const beginScreenSession = onCall(async request => {
  const elderUid = uid(request.auth);
  const id = familyId(request.data?.familyId);
  let input;
  try { input = validScreenSessionRequest(request.data); }
  catch (e) { throw new HttpsError('invalid-argument', e instanceof Error ? e.message : 'Invalid request.'); }
  const family = db.doc(`families/${id}`);
  const sessionRef = family.collection('screenSession').doc('current');
  await db.runTransaction(async tx => {
    const [f, consent] = await Promise.all([tx.get(family), tx.get(family.collection('screenConsent').doc('current'))]);
    if (f.data()?.elderUid !== elderUid) throw new HttpsError('permission-denied', 'Not the paired phone.');
    if (!screenConsentActive(consent.data(), input.epoch)) throw new HttpsError('failed-precondition', 'Screen sharing permission is not active on this phone.');
    const existing = await tx.get(sessionRef);
    if (existing.data()?.active === true) throw new HttpsError('failed-precondition', 'Another screen-sharing session is already active.');
    tx.set(sessionRef, { sessionId: input.sessionId, epoch: input.epoch, state: 'live', active: true, startedBy: 'elder', startedAt: FieldValue.serverTimestamp(), stoppedAt: FieldValue.delete(), stoppedBy: FieldValue.delete(), expiresAt: Timestamp.fromMillis(Date.now() + 30 * 60 * 1000) });
  });
  const status = (await family.collection('lockStatus').doc('current').get()).data();
  if (status?.deviceToken) {
    try { await getMessaging().send({ token: status.deviceToken, data: { kind: 'screen-session', familyId: id }, android: { priority: 'high', ttl: 60000 } }); }
    catch (e) { console.warn('Screen-session status push failed', e); }
  }
  return { ok: true };
});

/** Either the paired phone or the paired owner can end a session; ending is never rate-limited by consent. */
export const endScreenSession = onCall(async request => {
  const caller = uid(request.auth);
  const id = familyId(request.data?.familyId);
  const family = db.doc(`families/${id}`);
  const sessionRef = family.collection('screenSession').doc('current');
  await db.runTransaction(async tx => {
    const [f, session] = await Promise.all([tx.get(family), tx.get(sessionRef)]);
    const member = f.data()?.ownerUid === caller || f.data()?.elderUid === caller;
    if (!member) throw new HttpsError('permission-denied', 'Not part of this family.');
    const viewer: 'owner' | 'elder' = f.data()?.ownerUid === caller ? 'owner' : 'elder';
    // Ending twice is safe: an already-ended or missing session is not an error for a family member.
    if (!canEndScreenSession(caller, f.data(), session.data(), viewer)) return;
    tx.set(sessionRef, { active: false, state: 'ended', stoppedAt: FieldValue.serverTimestamp(), stoppedBy: viewer }, { merge: true });
    // Session metadata only: no frame or screen content is kept in the history.
    tx.set(family.collection('screenHistory').doc(String(session.data()?.sessionId)), { sessionId: session.data()?.sessionId, startedAt: session.data()?.startedAt ?? FieldValue.serverTimestamp(), endedAt: FieldValue.serverTimestamp(), stoppedBy: viewer }, { merge: true });
  });
  try { await db.doc(`families/${id}/screenFrame/current`).delete(); } catch (e) { console.warn('Screen frame cleanup failed', e); }
  const status = (await family.collection('lockStatus').doc('current').get()).data();
  if (status?.deviceToken) {
    try { await getMessaging().send({ token: status.deviceToken, data: { kind: 'screen-session', familyId: id }, android: { priority: 'high', ttl: 60000 } }); }
    catch (e) { console.warn('Screen-session stop push failed', e); }
  }
  return { ok: true };
});
