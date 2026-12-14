// Self-signed TLS certificate for the companion. The Android app pins its SHA-256 fingerprint
// (delivered during pairing), so the connection is encrypted and authenticated without a CA.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { DATA_DIR, ensureDirs } from './config.js';

const KEY = path.join(DATA_DIR, 'server.key');
const CERT = path.join(DATA_DIR, 'server.crt');

function findOpenssl() {
  const candidates = [
    'openssl',
    'C:\\Program Files\\Git\\usr\\bin\\openssl.exe',
    'C:\\Program Files\\Git\\mingw64\\bin\\openssl.exe',
    'C:\\Program Files\\OpenSSL-Win64\\bin\\openssl.exe',
  ];
  for (const c of candidates) {
    try { execFileSync(c, ['version'], { stdio: 'ignore' }); return c; } catch { /* next */ }
  }
  return null;
}

export function loadOrCreateCert() {
  ensureDirs();
  if (!fs.existsSync(KEY) || !fs.existsSync(CERT)) {
    const openssl = findOpenssl();
    if (!openssl) {
      throw new Error('OpenSSL was not found. Install Git for Windows (it includes OpenSSL) and run the launcher again.');
    }
    execFileSync(openssl, [
      'req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1',
      '-nodes', '-keyout', KEY, '-out', CERT, '-days', '3650',
      '-subj', '/CN=Claude Auto Companion',
    ], { stdio: 'ignore' });
  }
  const key = fs.readFileSync(KEY);
  const cert = fs.readFileSync(CERT);
  const x509 = new crypto.X509Certificate(cert);
  // fingerprint256 is "AA:BB:..." of the DER certificate; the app compares the same value.
  const fingerprint = x509.fingerprint256.replace(/:/g, '').toLowerCase();
  return { key, cert, fingerprint };
}

/** Short human-checkable form shown on the PC and the phone during manual pairing. */
export const shortFingerprint = (fp) => fp.slice(0, 16).toUpperCase().match(/.{4}/g).join('-');
