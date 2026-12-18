const ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

/** Generates a human-friendly Invite code like "ALBA-7K3M" that avoids ambiguous 0/O/1/I characters. */
export function generateInviteCode(teamName: string): string {
  const prefix = teamName
    .toUpperCase()
    .replace(/[^A-Z0-9]/g, "")
    .slice(0, 4)
    .padEnd(4, "X");
  const bytes = new Uint8Array(6);
  crypto.getRandomValues(bytes);
  let suffix = "";
  for (const b of bytes) {
    suffix += ALPHABET[b % ALPHABET.length]!;
  }
  return `${prefix}-${suffix}`;
}

export function normalizeInviteCode(input: string): string {
  return input.trim().toUpperCase().replace(/\s+/g, "");
}
