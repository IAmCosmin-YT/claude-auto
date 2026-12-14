// Integration test: starts the real companion server on a scratch data folder and exercises
// pairing, auth, WebSocket protocol, media serving and the phone-only remote desktop.
// Run: npm test   (needs FFmpeg on PATH; does not inject any input into the desktop)
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawn, execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import https from 'node:https';
import crypto from 'node:crypto';
import WebSocket from 'ws';
import tls from 'node:tls';

const PORT = 18787;
const home = fs.mkdtempSync(path.join(os.tmpdir(), 'claude-auto-test-'));
const project = fs.mkdtempSync(path.join(os.tmpdir(), 'claude-auto-proj-'));
let proc; let token; let fingerprint;

const agent = new https.Agent({ rejectUnauthorized: false });
function req(method, p, body, auth, extra = {}) {
  return new Promise((resolve, reject) => {
    const r = https.request({ host: '127.0.0.1', port: PORT, path: p, method, agent, headers: { 'content-type': 'application/json', ...(auth ? { authorization: `Bearer ${auth}` } : {}), ...extra } }, (res) => {
      const peer = res.socket.getPeerCertificate?.();
      const chunks = []; res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        const buf = Buffer.concat(chunks);
        let json = null; try { json = JSON.parse(buf.toString()); } catch { /* binary */ }
        resolve({ status: res.statusCode, json, buf, headers: res.headers, peer });
      });
    });
    r.on('error', reject);
    if (body) r.write(JSON.stringify(body));
    r.end();
  });
}
const local = (p, method = 'GET') => fetch(`http://127.0.0.1:${PORT + 1}${p}`, { method }).then((r) => r.json());

function ws(client, extra = {}) {
  return new Promise((resolve, reject) => {
    const s = new WebSocket(`wss://127.0.0.1:${PORT}/ws?client=${client}`, { headers: { authorization: `Bearer ${token}`, ...extra }, rejectUnauthorized: false });
    const inbox = []; const bins = [];
    s.on('message', (d, isBinary) => { if (isBinary) bins.push(d); else inbox.push(JSON.parse(String(d))); });
    s.on('open', () => resolve({ s, inbox, bins }));
    s.on('error', reject);
  });
}
const waitFor = async (fn, ms = 15000) => { const t = Date.now(); while (Date.now() - t < ms) { const v = fn(); if (v) return v; await new Promise((r) => setTimeout(r, 100)); } throw new Error('timeout'); };

before(async () => {
  proc = spawn(process.execPath, ['src/server.js'], { env: { ...process.env, CLAUDE_AUTO_HOME: home, CLAUDE_AUTO_PROJECT: project, CLAUDE_AUTO_PORT: String(PORT), CLAUDE_AUTO_REMOTE_ACCESS: '0' }, stdio: ['ignore', 'pipe', 'pipe'] });
  let out = '';
  proc.stdout.on('data', (d) => { out += d; });
  proc.stderr.on('data', (d) => { out += d; });
  await waitFor(() => out.includes('listening'), 20000);
});

after(() => { proc?.kill(); });

test('rejects unpaired requests and wrong codes', async () => {
  assert.equal((await req('GET', '/api/status')).status, 401);
  assert.equal((await req('POST', '/api/pair', { code: '000000' })).status, 403);
});

test('pairs with the 6-digit code and pins the certificate', async () => {
  const info = await local('/pair.json');
  assert.match(info.code, /^\d{6}$/);
  assert.match(info.uri, /^claudeauto:\/\/pair\?/);
  const r = await req('POST', '/api/pair', { code: info.code, deviceName: 'Test phone' });
  assert.equal(r.status, 200);
  token = r.json.token;
  fingerprint = r.json.fingerprint;
  const raw = await new Promise((resolve, reject) => {
    const sock = tls.connect({ host: '127.0.0.1', port: PORT, rejectUnauthorized: false }, () => { resolve(sock.getPeerCertificate().raw); sock.end(); });
    sock.on('error', reject);
  });
  const peerFp = crypto.createHash('sha256').update(raw).digest('hex');
  assert.equal(peerFp, fingerprint, 'fingerprint returned at pairing matches the TLS certificate');
  // Code is single-use.
  assert.equal((await req('POST', '/api/pair', { code: info.code })).status, 403);
  // Token stored hashed, never in clear.
  const cfg = fs.readFileSync(path.join(home, 'config.json'), 'utf8');
  assert.ok(!cfg.includes(token));
});

test('QR secret also pairs', async () => {
  const info = await local('/pair.json');
  const secret = new URL(info.uri.replace('claudeauto://', 'http://x/')).searchParams.get('s');
  const r = await req('POST', '/api/pair', { secret, deviceName: 'QR phone' });
  assert.equal(r.status, 200);
});

test('status and diagnostics', async () => {
  const r = await req('GET', '/api/status', null, token);
  assert.equal(r.status, 200);
  assert.equal(r.json.projectDir, project);
  assert.equal(r.json.diagnostics.ffmpeg, true);
});

test('websocket hello and prompt round-trip reaches Claude Code', async () => {
  const c = await ws('car');
  const hello = await waitFor(() => c.inbox.find((m) => m.type === 'hello'));
  assert.equal(hello.status.projectDir, project);
  c.s.send(JSON.stringify({ type: 'prompt', text: 'Reply with exactly the word PONG and nothing else.' }));
  await waitFor(() => c.inbox.find((m) => m.type === 'message' && m.message.role === 'user'));
  const end = await waitFor(() => c.inbox.find((m) => m.type === 'turn_end'), 180000);
  // Either Claude answered, or the server reported the sign-in problem clearly (not a crash).
  if (end.success) assert.match(end.text, /PONG/);
  else assert.ok(end.authProblem || end.text, `turn failed without explanation: ${JSON.stringify(end)}`);
  console.log('  turn_end:', end.success ? 'success' : `failed (${(end.authProblem || end.text).slice(0, 80)})`);
  c.s.close();
});

test('car sockets cannot use remote desktop; phone sockets get JPEG frames', async () => {
  const car = await ws('car');
  car.s.send(JSON.stringify({ type: 'rc_start' }));
  const err = await waitFor(() => car.inbox.find((m) => m.type === 'rc_error'));
  assert.match(err.message, /phone/);
  assert.equal(car.bins.length, 0);
  car.s.close();

  const phone = await ws('phone');
  phone.s.send(JSON.stringify({ type: 'rc_start', fps: 5, width: 640 }));
  const frame = await waitFor(() => phone.bins[0], 20000);
  assert.equal(frame[0], 0xff); assert.equal(frame[1], 0xd8);
  const scr = await waitFor(() => phone.inbox.find((m) => m.type === 'rc_screen'), 20000);
  assert.ok(scr.screen.w > 0 && scr.screen.h > 0);
  phone.s.send(JSON.stringify({ type: 'rc_stop' }));
  phone.s.close();
});

test('media pipeline transcodes and serves with range requests', async () => {
  const src = path.join(project, 'clip.mp4');
  execFileSync('ffmpeg', ['-y', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc=size=1280x720:rate=30', '-f', 'lavfi', '-i', 'sine=frequency=440', '-t', '2', '-pix_fmt', 'yuv420p', '-shortest', src]);
  process.env.CLAUDE_AUTO_HOME = home;
  const { addMedia } = await import('../src/media.js');
  const d = await addMedia(src, { caption: 'test' });
  assert.equal(d.kind, 'video');
  assert.ok(d.durationMs > 1500);
  // The server process reads the same index file.
  await new Promise((r) => setTimeout(r, 200));
  const list = await req('GET', '/api/media', null, token);
  assert.ok(list.json.media.some((m) => m.id === d.id));
  const full = await req('GET', d.url, null, token);
  assert.equal(full.status, 200);
  assert.equal(full.headers['content-type'], 'video/mp4');
  const part = await new Promise((resolve) => {
    https.get({ host: '127.0.0.1', port: PORT, path: d.url, agent, headers: { authorization: `Bearer ${token}`, range: 'bytes=0-99' } }, (res) => { res.resume(); resolve(res); });
  });
  assert.equal(part.statusCode, 206);
  assert.equal((await req('GET', d.thumbUrl, null, token)).headers['content-type'], 'image/jpeg');
  assert.equal((await req('GET', d.url)).status, 401);
});

test('mobile data: identity proof, encrypted rendezvous and tunnel rules', async () => {
  // 1. The proof is signed by the key of the certificate the phone pinned.
  const nonce = crypto.randomBytes(24).toString('base64url');
  const pr = await req('GET', `/api/proof?n=${nonce}`);
  assert.equal(pr.status, 200);
  const der = Buffer.from(pr.json.cert, 'base64');
  assert.equal(crypto.createHash('sha256').update(der).digest('hex'), fingerprint);
  const pub = new crypto.X509Certificate(der).publicKey;
  assert.ok(crypto.verify('sha256', Buffer.from(`claude-auto-proof:${nonce}`), pub, Buffer.from(pr.json.sig, 'base64')), 'signature verifies');
  assert.ok(!crypto.verify('sha256', Buffer.from('claude-auto-proof:other'), pub, Buffer.from(pr.json.sig, 'base64')), 'bound to the nonce');
  assert.equal((await req('GET', '/api/proof?n=x')).status, 400);

  // 2. Sealed addresses round-trip, use the iv|ciphertext|tag layout, and fail with another key.
  const { sealAddress, openAddress } = await import('../src/tunnel.js');
  const key = crypto.randomBytes(32).toString('base64url');
  const sealed = sealAddress('https://abc-def.trycloudflare.com', key);
  assert.equal(openAddress(sealed, key).u, 'https://abc-def.trycloudflare.com');
  const raw = Buffer.from(sealed, 'base64url');
  const d = crypto.createDecipheriv('aes-256-gcm', Buffer.from(key, 'base64url'), raw.subarray(0, 12));
  d.setAuthTag(raw.subarray(raw.length - 16));
  assert.match(Buffer.concat([d.update(raw.subarray(12, raw.length - 16)), d.final()]).toString(), /trycloudflare/);
  assert.throws(() => openAddress(sealed, crypto.randomBytes(32).toString('base64url')));

  // 3. On the local network the phone receives the rendezvous topic and key...
  const lan = await ws('app');
  const hello = await waitFor(() => lan.inbox.find((m) => m.type === 'hello'));
  assert.match(hello.relay.topic, /^claude-auto-[0-9a-f]{32}$/);
  assert.ok(Buffer.from(hello.relay.key, 'base64url').length === 32);
  lan.s.close();
  // ...but never through the tunnel.
  const tun = await ws('app', { 'cf-connecting-ip': '203.0.113.7' });
  const hello2 = await waitFor(() => tun.inbox.find((m) => m.type === 'hello'));
  assert.equal(hello2.relay.key, undefined);
  assert.equal(hello2.relay.topic, undefined);
  tun.s.close();

  // 4. The 6-digit code cannot be used through the tunnel.
  const info = await local('/pair.json');
  const viaTunnel = await req('POST', '/api/pair', { code: info.code }, null, { 'cf-connecting-ip': '203.0.113.7' });
  assert.equal(viaTunnel.status, 403);
  assert.match(viaTunnel.json.error, /home network/);
  assert.equal(info.remoteAccess.state, 'off');
});
