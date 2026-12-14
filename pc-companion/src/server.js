// Claude Auto companion server.
//  - HTTPS + WebSocket on 0.0.0.0:<port> for the paired Android app (TLS with a pinned
//    self-signed certificate, bearer-token auth per device).
//  - Plain HTTP on 127.0.0.1:<port+1> only, for the pairing page shown on this PC.
import fs from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import path from 'node:path';
import os from 'node:os';
import { fileURLToPath } from 'node:url';
import { WebSocketServer } from 'ws';
import QRCode from 'qrcode';
import qrTerminal from 'qrcode-terminal';
import { loadConfig, updateConfig, findDeviceByToken, addDevice, removeDevice, saveConfig, DATA_DIR } from './config.js';
import { loadOrCreateCert, shortFingerprint } from './tls.js';
import { getPairing, checkPairing, pairingUri, hostCandidates, rotatePairing } from './pairing.js';
import { getMedia, mediaFile, listMedia, ffmpegPath, run } from './media.js';
import { ClaudeBridge } from './claudeBridge.js';
import { RemoteDesktop } from './remoteDesktop.js';
import { profiles, activeProfile, applyProfileEnv, addProfile, removeProfile, openLoginWindow, catalog, forgetCatalog, listFolders, rememberProject } from './accounts.js';
import { Tunnel, rendezvous, proof, RENDEZVOUS_BASE } from './tunnel.js';

const VERSION = '1.0.0';
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const cfg = loadConfig();
const { key, cert, fingerprint } = loadOrCreateCert();
const bridge = new ClaudeBridge();
const clients = new Set();
bridge.clientCount = () => clients.size;

const log = (...a) => console.log(new Date().toLocaleTimeString(), ...a);
const tunnel = new Tunnel(cfg.port, log);
applyProfileEnv();

/** Requests that came in through the Cloudflare tunnel carry the real client address here. */
const viaTunnel = (req) => typeof req.headers['cf-connecting-ip'] === 'string';
const clientIp = (req) => (viaTunnel(req) ? `cf:${req.headers['cf-connecting-ip']}` : req.socket.remoteAddress || '');

/** What a paired phone needs to find this PC away from home. */
function relayInfo() {
  const r = rendezvous();
  return { url: tunnel.url, topic: r.topic, key: r.key, base: RENDEZVOUS_BASE };
}

// ---- helpers ---------------------------------------------------------------------------------

function json(res, code, body) {
  const s = JSON.stringify(body);
  res.writeHead(code, { 'content-type': 'application/json', 'cache-control': 'no-store', 'content-length': Buffer.byteLength(s) });
  res.end(s);
}

function readBody(req, limit = 64 * 1024) {
  return new Promise((resolve, reject) => {
    let size = 0; const chunks = [];
    req.on('data', (c) => { size += c.length; if (size > limit) { reject(new Error('too large')); req.destroy(); } else chunks.push(c); });
    req.on('end', () => { try { resolve(chunks.length ? JSON.parse(Buffer.concat(chunks).toString('utf8')) : {}); } catch (e) { reject(e); } });
    req.on('error', reject);
  });
}

function bearer(req) {
  const h = req.headers.authorization || '';
  return h.startsWith('Bearer ') ? h.slice(7).trim() : '';
}

function authDevice(req) {
  const d = findDeviceByToken(bearer(req));
  if (d) { d.lastSeen = Date.now(); }
  return d;
}

const pairAttempts = new Map(); // ip -> [timestamps]
function rateLimited(ip) {
  const now = Date.now();
  const list = (pairAttempts.get(ip) || []).filter((t) => now - t < 60000);
  list.push(now);
  pairAttempts.set(ip, list);
  return list.length > 10;
}

function serveFile(req, res, file, mime) {
  let stat;
  try { stat = fs.statSync(file); } catch { return json(res, 404, { error: 'missing' }); }
  const range = /bytes=(\d*)-(\d*)/.exec(req.headers.range || '');
  const headers = { 'content-type': mime, 'accept-ranges': 'bytes', 'cache-control': 'private, max-age=86400' };
  if (range) {
    let start = range[1] ? parseInt(range[1], 10) : 0;
    let end = range[2] ? parseInt(range[2], 10) : stat.size - 1;
    if (!range[1] && range[2]) { start = Math.max(0, stat.size - parseInt(range[2], 10)); end = stat.size - 1; }
    if (start >= stat.size || end >= stat.size || start > end) { res.writeHead(416, { 'content-range': `bytes */${stat.size}` }); return res.end(); }
    res.writeHead(206, { ...headers, 'content-range': `bytes ${start}-${end}/${stat.size}`, 'content-length': end - start + 1 });
    if (req.method === 'HEAD') return res.end();
    fs.createReadStream(file, { start, end }).pipe(res);
  } else {
    res.writeHead(200, { ...headers, 'content-length': stat.size });
    if (req.method === 'HEAD') return res.end();
    fs.createReadStream(file).pipe(res);
  }
}

async function diagnostics() {
  const ff = await run(ffmpegPath(), ['-version'], { timeoutMs: 8000 }).then(() => true).catch(() => false);
  return {
    serverVersion: VERSION, hostname: os.hostname(), platform: `${os.type()} ${os.release()}`, node: process.version,
    ffmpeg: ff, hosts: hostCandidates(), port: cfg.port, fingerprint: shortFingerprint(fingerprint),
    remoteDesktop: !!cfg.remoteDesktopEnabled,
    remoteAccess: tunnel.info(),
    projectDirExists: !!cfg.projectDir && fs.existsSync(cfg.projectDir), connectedClients: clients.size,
    devices: cfg.devices.map((d) => ({ id: d.id, name: d.name, lastSeen: d.lastSeen })),
  };
}

// ---- HTTPS API (phone/car) -------------------------------------------------------------------

async function api(req, res) {
  const url = new URL(req.url, 'https://x');
  const p = url.pathname;
  try {
    if (p === '/api/ping') return json(res, 200, { ok: true, app: 'claude-auto', version: VERSION });

    // Identity proof (no token needed): signs the phone's nonce with this PC's TLS key.
    if (p === '/api/proof') {
      const nonce = String(url.searchParams.get('n') || '');
      if (!/^[A-Za-z0-9_-]{16,128}$/.test(nonce)) return json(res, 400, { error: 'bad nonce' });
      return json(res, 200, proof(nonce, key, cert));
    }

    if (p === '/api/pair' && req.method === 'POST') {
      const ip = clientIp(req);
      if (rateLimited(ip)) return json(res, 429, { error: 'Too many attempts, wait a minute.' });
      const body = await readBody(req);
      if (viaTunnel(req) && !body.secret) {
        return json(res, 403, { error: 'Pair on your home network, or scan the QR code from the PC.' });
      }
      if (!checkPairing({ code: body.code, secret: body.secret })) {
        log(`Pairing rejected from ${ip}`);
        return json(res, 403, { error: 'Wrong or expired pairing code.' });
      }
      const { device, token } = addDevice(body.deviceName);
      log(`Paired new device "${device.name}" from ${ip}`);
      printPairing();
      return json(res, 200, { token, deviceId: device.id, serverName: os.hostname(), fingerprint, hosts: hostCandidates(), port: cfg.port, relay: relayInfo() });
    }

    const device = authDevice(req);
    if (!device) return json(res, 401, { error: 'Not paired or token revoked.' });

    if (p === '/api/status') return json(res, 200, { ...bridge.status(), diagnostics: await diagnostics() });
    if (p === '/api/sessions') return json(res, 200, { sessions: await bridge.sessions(url.searchParams.get('all') ? 60 : 30, !!url.searchParams.get('all')), projectDir: loadConfig().projectDir });
    if (p === '/api/catalog') {
      const c = loadConfig();
      let cat = { models: [], account: {} }; let error = '';
      try { cat = await catalog(!!url.searchParams.get('refresh')); } catch (e) { error = e.message; }
      return json(res, 200, {
        ...cat, error, model: c.model || '', effort: c.effort || '',
        profiles: profiles().map((x) => ({ id: x.id, name: x.name })), activeProfile: activeProfile().id,
        projectDir: c.projectDir, recentProjects: [...new Set([c.projectDir, ...(c.recentProjects || [])].filter(Boolean))],
      });
    }
    if (p === '/api/folders') {
      try { return json(res, 200, listFolders(url.searchParams.get('path') || '')); } catch (e) { return json(res, 400, { error: e.message }); }
    }
    if (p === '/api/accounts' && req.method === 'POST') {
      const body = await readBody(req);
      if (body.action === 'add') { const prof = addProfile(body.name); openLoginWindow(prof.id); return json(res, 200, { ok: true, id: prof.id }); }
      if (body.action === 'login') { openLoginWindow(String(body.id || '')); forgetCatalog(); return json(res, 200, { ok: true }); }
      if (body.action === 'remove') { removeProfile(String(body.id || '')); applyProfileEnv(); await bridge.selectSession(''); return json(res, 200, { ok: true }); }
      if (body.action === 'switch') {
        if (!profiles().some((x) => x.id === body.id)) return json(res, 400, { error: 'unknown account' });
        updateConfig({ activeProfile: body.id });
        applyProfileEnv();
        log(`Claude Code account: ${activeProfile().name}`);
        await bridge.selectSession(''); // chats belong to an account: start fresh
        broadcast({ type: 'status', status: bridge.status() });
        return json(res, 200, { ok: true });
      }
      return json(res, 400, { error: 'unknown action' });
    }
    if (p === '/api/history') return json(res, 200, { sessionId: bridge.sessionId, messages: bridge.sessionId ? await bridge.history(bridge.sessionId) : [] });
    if (p === '/api/media') return json(res, 200, { media: listMedia(url.searchParams.get('session') || '') });
    if (p === '/api/settings' && req.method === 'POST') {
      const body = await readBody(req);
      const patch = {};
      if (['default', 'acceptEdits', 'bypassPermissions', 'plan', 'auto'].includes(body.permissionMode)) patch.permissionMode = body.permissionMode;
      if (typeof body.model === 'string') patch.model = body.model.slice(0, 80);
      if (['', 'low', 'medium', 'high', 'xhigh', 'max'].includes(body.effort)) patch.effort = body.effort;
      let folderChanged = false;
      if (typeof body.projectDir === 'string' && body.projectDir) {
        const dir = path.resolve(body.projectDir);
        if (!fs.existsSync(dir) || !fs.statSync(dir).isDirectory()) return json(res, 400, { error: 'That folder does not exist on the PC.' });
        if (dir !== loadConfig().projectDir) { rememberProject(dir); folderChanged = true; log(`Project folder: ${dir}`); }
      }
      if (Number.isFinite(body.maxClipSeconds)) patch.maxClipSeconds = Math.max(3, Math.min(120, body.maxClipSeconds));
      if (typeof body.clipAudioDevice === 'string') patch.clipAudioDevice = body.clipAudioDevice.slice(0, 200);
      updateConfig(patch);
      // A chat belongs to its folder: switching folders starts a new chat unless one is chosen next.
      if (folderChanged && !body.keepSession) await bridge.selectSession(''); else await bridge.restart();
      broadcast({ type: 'status', status: bridge.status() });
      return json(res, 200, { ok: true, settings: { permissionMode: cfg.permissionMode, model: cfg.model, maxClipSeconds: cfg.maxClipSeconds, clipAudioDevice: cfg.clipAudioDevice } });
    }
    if (p === '/api/unpair' && req.method === 'POST') { removeDevice(device.id); return json(res, 200, { ok: true }); }

    const mm = /^\/media\/([A-Za-z0-9_-]+)$/.exec(p);
    if (mm && (req.method === 'GET' || req.method === 'HEAD')) {
      const item = getMedia(mm[1]);
      if (!item) return json(res, 404, { error: 'unknown media' });
      const { file, mime } = mediaFile(item, url.searchParams.get('v'));
      return serveFile(req, res, file, mime);
    }
    return json(res, 404, { error: 'not found' });
  } catch (e) {
    return json(res, 500, { error: e.message });
  }
}

const server = https.createServer({ key, cert, minVersion: 'TLSv1.2' }, api);

// ---- WebSocket -------------------------------------------------------------------------------

const wss = new WebSocketServer({ noServer: true, maxPayload: 256 * 1024 });

function send(ws, obj) { if (ws.readyState === 1) ws.send(JSON.stringify(obj)); }
function broadcast(obj) { for (const ws of clients) send(ws, obj); }

bridge.on('event', (e) => broadcast(e));

// Remote desktop frames go only to phone sockets that asked for them; slow links drop frames
// instead of queueing them.
const remote = new RemoteDesktop({
  onFrame: (jpeg) => {
    for (const ws of clients) {
      if (!ws.rcViewing || ws.readyState !== 1) continue;
      if (ws.bufferedAmount > 1.5 * 1024 * 1024) continue;
      ws.send(jpeg, { binary: true });
    }
  },
  onInfo: (m) => { for (const ws of clients) if (ws.role === 'phone') send(ws, m); },
});

server.on('upgrade', (req, socket, head) => {
  const url = new URL(req.url, 'https://x');
  if (url.pathname !== '/ws') { socket.destroy(); return; }
  const device = authDevice(req);
  if (!device) { socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n'); socket.destroy(); return; }
  wss.handleUpgrade(req, socket, head, (ws) => {
    ws.device = device;
    ws.isAlive = true;
    // The app says which surface opened this socket. Remote desktop is phone-only by design:
    // the car screen never receives the desktop stream and cannot inject input.
    ws.role = url.searchParams.get('client') === 'phone' ? 'phone' : 'car';
    ws.rcId = `${device.id}:${Math.random().toString(36).slice(2)}`;
    clients.add(ws);
    saveConfig();
    log(`Connected: ${device.name} (${clients.size} client${clients.size === 1 ? '' : 's'})`);
    ws.viaTunnel = viaTunnel(req);
    // The rendezvous key only travels over the pinned LAN connection, never through the tunnel.
    send(ws, { type: 'hello', version: VERSION, serverName: os.hostname(), status: bridge.status(), relay: ws.viaTunnel ? { url: tunnel.url } : relayInfo() });
    if (bridge.sessionId) bridge.history(bridge.sessionId).then((messages) => send(ws, { type: 'history', sessionId: bridge.sessionId, messages }));
    ws.on('pong', () => { ws.isAlive = true; });
    ws.on('message', (data) => onClientMessage(ws, data));
    ws.on('close', () => { clients.delete(ws); remote.removeViewer(ws.rcId); log(`Disconnected: ${device.name}`); });
    ws.on('error', () => {});
  });
});

async function onClientMessage(ws, data) {
  let m;
  try { m = JSON.parse(String(data)); } catch { return; }
  try {
    switch (m.type) {
      case 'prompt': bridge.send(String(m.text || '').slice(0, 20000)); break;
      case 'interrupt': await bridge.interrupt(); break;
      case 'permission_response': bridge.respondPermission(m.requestId, !!m.allow, !!m.always); break;
      case 'select_session': await bridge.selectSession(m.sessionId || ''); break;
      case 'list_sessions': send(ws, { type: 'sessions', sessions: await bridge.sessions() }); break;
      case 'get_history': send(ws, { type: 'history', sessionId: bridge.sessionId, messages: bridge.sessionId ? await bridge.history(bridge.sessionId) : [] }); break;
      case 'get_status': send(ws, { type: 'status', status: bridge.status() }); break;
      case 'ping': send(ws, { type: 'pong', t: m.t }); break;
      case 'rc_start':
      case 'rc_stop':
      case 'rc_input': {
        if (ws.role !== 'phone') { send(ws, { type: 'rc_error', message: 'Remote desktop is only available from the phone app.' }); break; }
        if (!cfg.remoteDesktopEnabled) { send(ws, { type: 'rc_error', message: 'Remote desktop is turned off on the PC (launcher setting).' }); break; }
        if (m.type === 'rc_start') {
          // Quality changes and rotation resend rc_start on the same socket: only log real opens.
          if (!ws.rcViewing) log(`Remote desktop opened by ${ws.device.name}`);
          ws.rcViewing = true; remote.addViewer(ws.rcId, m);
        }
        else if (m.type === 'rc_stop') { ws.rcViewing = false; remote.removeViewer(ws.rcId); }
        else remote.input(m);
        break;
      }
      default: break;
    }
  } catch (e) {
    send(ws, { type: 'error', code: 'request_failed', message: e.message });
  }
}

const heartbeat = setInterval(() => {
  for (const ws of clients) {
    if (!ws.isAlive) { ws.terminate(); clients.delete(ws); continue; }
    ws.isAlive = false;
    try { ws.ping(); } catch { /* ignore */ }
  }
}, 20000);

// ---- Local pairing page (127.0.0.1 only) -----------------------------------------------------

const local = http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://x');
  if (url.pathname === '/' || url.pathname === '/pair') {
    const html = fs.readFileSync(path.join(__dirname, '..', 'public', 'pair.html'), 'utf8');
    res.writeHead(200, { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' });
    return res.end(html);
  }
  if (url.pathname === '/pair.json') {
    const uri = pairingUri({ port: cfg.port, fingerprint });
    const qr = await QRCode.toDataURL(uri, { margin: 1, width: 360, color: { dark: '#0b1430', light: '#ffffff' } });
    return json(res, 200, {
      code: getPairing().code, expires: getPairing().expires, uri, qr, hosts: hostCandidates(), port: cfg.port,
      fingerprint: shortFingerprint(fingerprint), hostname: os.hostname(), projectDir: cfg.projectDir,
      devices: cfg.devices.map((d) => ({ id: d.id, name: d.name, lastSeen: d.lastSeen })), connected: clients.size, status: bridge.status(),
      remoteAccess: tunnel.info(),
    });
  }
  if (url.pathname === '/rotate' && req.method === 'POST') { rotatePairing(); printPairing(); return json(res, 200, { ok: true }); }
  const rm = /^\/devices\/([\w-]+)\/remove$/.exec(url.pathname);
  if (rm && req.method === 'POST') {
    removeDevice(rm[1]);
    for (const ws of clients) if (ws.device.id === rm[1]) ws.close(4001, 'revoked');
    return json(res, 200, { ok: true });
  }
  res.writeHead(404); res.end();
});

function printPairing() {
  const p = getPairing();
  const uri = pairingUri({ port: cfg.port, fingerprint });
  console.log('\n  ── Pair the Claude Auto app ─────────────────────────────');
  console.log(`  Code: ${p.code.slice(0, 3)} ${p.code.slice(3)}    (valid 10 minutes)`);
  console.log(`  PC address: ${hostCandidates().join(', ')}  port ${cfg.port}`);
  console.log(`  Certificate: ${shortFingerprint(fingerprint)}`);
  console.log(`  Pairing page: http://127.0.0.1:${cfg.port + 1}/\n`);
  qrTerminal.generate(uri, { small: true }, (q) => console.log(q.split('\n').map((l) => `  ${l}`).join('\n')));
}

// ---- start -----------------------------------------------------------------------------------

server.listen(cfg.port, '0.0.0.0', () => {
  log(`Claude Auto companion ${VERSION} listening on https://0.0.0.0:${cfg.port}`);
  log(`Project folder: ${cfg.projectDir || '(not set)'}`);
  log(`Data folder: ${DATA_DIR}`);
  if (!cfg.projectDir) log('WARNING: no project folder set. Run the launcher or set CLAUDE_AUTO_PROJECT.');
  printPairing();
  tunnel.on('change', () => { for (const ws of clients) send(ws, { type: 'relay', relay: ws.viaTunnel ? { url: tunnel.url } : relayInfo() }); });
  tunnel.start();
});
server.on('error', (e) => {
  console.error(e.code === 'EADDRINUSE' ? `Port ${cfg.port} is already in use. Is the companion already running?` : e.message);
  process.exit(1);
});
local.listen(cfg.port + 1, '127.0.0.1');

function shutdown() {
  clearInterval(heartbeat);
  bridge.closeQuery();
  remote.shutdown();
  tunnel.stop();
  for (const ws of clients) ws.close(1001, 'server shutting down');
  server.close(); local.close();
  setTimeout(() => process.exit(0), 300);
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);
