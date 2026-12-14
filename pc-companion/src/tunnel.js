// Remote access over mobile data without opening any port on the router.
//
// cloudflared opens an outbound "quick tunnel" and gets a public https://<random>.trycloudflare.com
// address that forwards to this companion. That address changes every time the tunnel restarts,
// so the companion also publishes it to a private rendezvous: an unguessable ntfy.sh topic. The
// message is AES-256-GCM encrypted with a key that only paired phones receive (over the pinned LAN
// connection during pairing), so the relay only ever stores ciphertext.
//
// Before a phone sends its token through the tunnel it asks /api/proof for a signature made with
// this PC's TLS private key and checks it against the certificate fingerprint it pinned at
// pairing, so a stale or reassigned tunnel address can never receive the token.
import { spawn, execFileSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { EventEmitter } from 'node:events';
import { loadConfig, updateConfig, DATA_DIR } from './config.js';

export const RENDEZVOUS_BASE = 'https://ntfy.sh';
const TUNNEL_RE = /https:\/\/[a-z0-9-]+\.trycloudflare\.com/i;
const REPUBLISH_MS = 6 * 3600 * 1000; // ntfy keeps messages ~12 h

export function findCloudflared() {
  const candidates = [
    process.env.CLAUDE_AUTO_CLOUDFLARED,
    path.join(DATA_DIR, 'bin', 'cloudflared.exe'),
    'C:\\Program Files (x86)\\cloudflared\\cloudflared.exe',
    'C:\\Program Files\\cloudflared\\cloudflared.exe',
    process.env.LOCALAPPDATA && path.join(process.env.LOCALAPPDATA, 'Microsoft', 'WinGet', 'Links', 'cloudflared.exe'),
  ].filter(Boolean);
  for (const c of candidates) if (fs.existsSync(c)) return c;
  try {
    const out = execFileSync('where', ['cloudflared'], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] });
    const first = out.split(/\r?\n/).find((l) => l.trim());
    if (first) return first.trim();
  } catch { /* not on PATH */ }
  return '';
}

/** Per-PC rendezvous topic + key, created once and shared with every paired phone. */
export function rendezvous() {
  const cfg = loadConfig();
  if (!cfg.rendezvous?.topic || !cfg.rendezvous?.key) {
    updateConfig({
      rendezvous: {
        topic: `claude-auto-${crypto.randomBytes(16).toString('hex')}`,
        key: crypto.randomBytes(32).toString('base64url'),
      },
    });
  }
  return loadConfig().rendezvous;
}

/** iv(12) | ciphertext | tag(16), base64url: the layout javax.crypto AES/GCM expects. */
export function sealAddress(url, keyB64) {
  const key = Buffer.from(keyB64, 'base64url');
  const iv = crypto.randomBytes(12);
  const c = crypto.createCipheriv('aes-256-gcm', key, iv);
  const body = Buffer.concat([c.update(JSON.stringify({ u: url, t: Date.now() }), 'utf8'), c.final()]);
  return Buffer.concat([iv, body, c.getAuthTag()]).toString('base64url');
}

export function openAddress(sealed, keyB64) {
  const raw = Buffer.from(sealed, 'base64url');
  const d = crypto.createDecipheriv('aes-256-gcm', Buffer.from(keyB64, 'base64url'), raw.subarray(0, 12));
  d.setAuthTag(raw.subarray(raw.length - 16));
  return JSON.parse(Buffer.concat([d.update(raw.subarray(12, raw.length - 16)), d.final()]).toString('utf8'));
}

/** Signature proving this PC holds the private key of the pinned certificate. */
export function proof(nonce, keyPem, certPem) {
  const data = Buffer.from(`claude-auto-proof:${nonce}`, 'utf8');
  const sig = crypto.sign('sha256', data, keyPem); // DER-encoded ECDSA, as Java's SHA256withECDSA expects
  const der = new crypto.X509Certificate(certPem).raw;
  return { cert: der.toString('base64'), sig: sig.toString('base64') };
}

export class Tunnel extends EventEmitter {
  constructor(port, log = console.log) {
    super();
    this.port = port;
    this.log = log;
    this.url = '';
    this.state = 'off'; // off | missing | starting | up | error
    this.detail = '';
    this.proc = null;
    this.stopped = false;
    this.backoff = 5000;
    this.republish = null;
  }

  start() {
    if (process.env.CLAUDE_AUTO_REMOTE_ACCESS === '0' || loadConfig().remoteAccess === false) {
      this.state = 'off'; this.detail = 'Turned off'; return;
    }
    const exe = findCloudflared();
    if (!exe) {
      this.state = 'missing';
      this.detail = 'cloudflared is not installed. Run the launcher (it offers to install it) or: winget install --id Cloudflare.cloudflared';
      this.log(`Mobile data access: ${this.detail}`);
      return;
    }
    rendezvous();
    this.spawn(exe);
    this.republish = setInterval(() => this.url && this.publish(), REPUBLISH_MS);
  }

  spawn(exe) {
    if (this.stopped) return;
    this.state = 'starting'; this.detail = ''; this.url = '';
    this.emit('change');
    const args = ['tunnel', '--no-autoupdate', '--url', `https://localhost:${this.port}`, '--no-tls-verify'];
    const p = spawn(exe, args, { windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] });
    this.proc = p;
    const onData = (buf) => {
      const m = buf.toString().match(TUNNEL_RE);
      if (m && m[0] !== this.url) {
        this.url = m[0];
        this.state = 'up';
        this.backoff = 5000;
        this.log(`Mobile data access ready: ${this.url}`);
        this.emit('change');
        this.publish();
      }
    };
    p.stdout.on('data', onData);
    p.stderr.on('data', onData);
    p.on('error', (e) => { this.state = 'error'; this.detail = e.message; });
    p.on('exit', (code) => {
      this.proc = null;
      if (this.stopped) return;
      this.state = 'error'; this.detail = `cloudflared exited (${code}), restarting`; this.url = '';
      this.emit('change');
      setTimeout(() => this.spawn(exe), this.backoff);
      this.backoff = Math.min(60000, this.backoff * 2);
    });
  }

  async publish() {
    const { topic, key } = rendezvous();
    try {
      const r = await fetch(`${RENDEZVOUS_BASE}/${topic}`, { method: 'POST', body: sealAddress(this.url, key), headers: { 'X-Title': 'claude-auto' } });
      if (!r.ok) throw new Error(`HTTP ${r.status}`);
    } catch (e) {
      this.log(`Could not publish the tunnel address (${e.message}); phones that are already connected still get it directly.`);
    }
  }

  info() { return { state: this.state, url: this.url, detail: this.detail }; }

  stop() {
    this.stopped = true;
    clearInterval(this.republish);
    if (this.proc) this.proc.kill();
  }
}
