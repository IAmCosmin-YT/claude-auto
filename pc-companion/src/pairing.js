// Pairing: the PC shows a 6-digit code (and a QR code carrying a long secret plus the TLS
// fingerprint). The phone exchanges either one for a long-lived random device token.
import crypto from 'node:crypto';
import os from 'node:os';

const CODE_TTL_MS = 10 * 60 * 1000;
const MAX_FAILURES = 5;

let current = null;

function fresh() {
  current = {
    code: String(crypto.randomInt(0, 1_000_000)).padStart(6, '0'),
    secret: crypto.randomBytes(18).toString('base64url'),
    expires: Date.now() + CODE_TTL_MS,
    failures: 0,
  };
  return current;
}

export function getPairing() {
  if (!current || Date.now() > current.expires) fresh();
  return current;
}

export function rotatePairing() { return fresh(); }

const eq = (a, b) => {
  const x = Buffer.from(String(a)); const y = Buffer.from(String(b));
  return x.length === y.length && crypto.timingSafeEqual(x, y);
};

/** Returns true when the code or QR secret is valid; rotates after success or too many failures. */
export function checkPairing({ code, secret }) {
  const p = getPairing();
  const ok = (secret && eq(secret, p.secret)) || (code && eq(String(code).trim(), p.code));
  if (ok) { fresh(); return true; }
  p.failures += 1;
  if (p.failures >= MAX_FAILURES) fresh();
  return false;
}

/** Candidate addresses the phone can try: LAN IPv4s first, Tailscale (100.64/10) last. */
export function hostCandidates() {
  const out = [];
  const tail = [];
  for (const [name, addrs] of Object.entries(os.networkInterfaces())) {
    for (const a of addrs || []) {
      if (a.family !== 'IPv4' || a.internal) continue;
      if (/vEthernet|VirtualBox|VMware|Hyper-V|WSL/i.test(name)) continue;
      const [o1, o2] = a.address.split('.').map(Number);
      if (o1 === 100 && o2 >= 64 && o2 <= 127) tail.push(a.address);
      else if (o1 === 169 && o2 === 254) continue;
      else out.push(a.address);
    }
  }
  return [...out, ...tail];
}

export function pairingUri({ port, fingerprint }) {
  const p = getPairing();
  const params = new URLSearchParams({
    h: hostCandidates().join(','),
    p: String(port),
    fp: fingerprint,
    s: p.secret,
    n: os.hostname(),
  });
  return `claudeauto://pair?${params.toString()}`;
}
