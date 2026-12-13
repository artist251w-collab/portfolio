/** Validate inputs before touching per-family state. The displayed number is public lock-screen text. */
export function parseLostRequest(input: unknown): { lost: boolean; contact: string } {
  if (!input || typeof input !== 'object') throw new Error('Invalid lost-mode request.');
  const data = input as Record<string, unknown>;
  if (typeof data.lost !== 'boolean') throw new Error('Lost must be true or false.');
  if (!data.lost) return { lost: false, contact: '' };
  if (typeof data.contact !== 'string') throw new Error('Enter a contact phone number.');
  const contact = data.contact.trim();
  if (!/^[+0-9 ()-]{3,30}$/.test(contact) || (contact.match(/[0-9]/g) || []).length < 3) throw new Error('Enter a contact phone number using digits, spaces, +, parentheses or hyphens.');
  return { lost: true, contact };
}

export function validLostConsent(data: unknown): data is { enabled: true; epoch: string } {
  if (!data || typeof data !== 'object') return false;
  const state = data as Record<string, unknown>;
  return state.enabled === true && typeof state.epoch === 'string' && /^[a-f0-9-]{36}$/.test(state.epoch);
}
