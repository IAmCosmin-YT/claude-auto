// Persistent configuration for the Claude Auto companion.
// Everything lives in %APPDATA%\ClaudeAuto (or CLAUDE_AUTO_HOME) so nothing secret sits in the
// project folder. No credentials are hardcoded: device tokens are random and stored hashed.
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import crypto from 'node:crypto';

export const DATA_DIR = process.env.CLAUDE_AUTO_HOME
  || path.join(process.env.APPDATA || path.join(os.homedir(), '.config'), 'ClaudeAuto');
export const MEDIA_DIR = path.join(DATA_DIR, 'media');
const CONFIG_FILE = path.join(DATA_DIR, 'config.json');

const DEFAULTS = {
  port: 8787,
  // Folder Claude Code works in. The launcher asks for it on first run.
  projectDir: '',
  // 'default' asks the car for every risky tool, 'acceptEdits' auto-approves file edits,
  // 'bypassPermissions' never asks. Changeable from the phone settings.
  permissionMode: 'acceptEdits',
  model: '', // empty = Claude Code's own default
  lastSessionId: '',
  // FFmpeg audio device for clip recording (dshow name), empty = video only.
  clipAudioDevice: '',
  maxClipSeconds: 30,
  // Phone-only remote desktop (screen + mouse + keyboard). Can be turned off from the launcher.
  remoteDesktopEnabled: true,
  // Mobile-data access through a Cloudflare quick tunnel (needs cloudflared installed).
  remoteAccess: true,
  // Reasoning effort for Claude Code ('' = the model's default).
  effort: '',
  // Extra Claude Code accounts (each its own CLAUDE_CONFIG_DIR) and which one is used.
  profiles: [],
  activeProfile: 'personal',
  recentProjects: [],
  // Encrypted rendezvous for the changing tunnel address (created on first use).
  rendezvous: null,
  devices: [], // { id, name, tokenHash, createdAt, lastSeen }
};

let cache = null;

export function ensureDirs() {
  fs.mkdirSync(DATA_DIR, { recursive: true });
  fs.mkdirSync(MEDIA_DIR, { recursive: true });
}

export function loadConfig() {
  if (cache) return cache;
  ensureDirs();
  let stored = {};
  try { stored = JSON.parse(fs.readFileSync(CONFIG_FILE, 'utf8')); } catch { /* first run */ }
  cache = { ...DEFAULTS, ...stored };
  if (process.env.CLAUDE_AUTO_PROJECT) cache.projectDir = process.env.CLAUDE_AUTO_PROJECT;
  if (process.env.CLAUDE_AUTO_REMOTE_DESKTOP === '0') cache.remoteDesktopEnabled = false;
  if (process.env.CLAUDE_AUTO_PORT) cache.port = Number(process.env.CLAUDE_AUTO_PORT);
  return cache;
}

export function saveConfig() {
  ensureDirs();
  const tmp = CONFIG_FILE + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(cache, null, 2));
  fs.renameSync(tmp, CONFIG_FILE);
}

export function updateConfig(patch) {
  Object.assign(loadConfig(), patch);
  saveConfig();
  return cache;
}

export const sha256 = (s) => crypto.createHash('sha256').update(s).digest('hex');

/** Constant-time lookup of a device by bearer token. */
export function findDeviceByToken(token) {
  if (!token || typeof token !== 'string') return null;
  const h = Buffer.from(sha256(token), 'hex');
  for (const d of loadConfig().devices) {
    const dh = Buffer.from(d.tokenHash, 'hex');
    if (dh.length === h.length && crypto.timingSafeEqual(dh, h)) return d;
  }
  return null;
}

export function addDevice(name) {
  const token = crypto.randomBytes(32).toString('base64url');
  const device = {
    id: crypto.randomUUID(),
    name: String(name || 'Android').slice(0, 60),
    tokenHash: sha256(token),
    createdAt: Date.now(),
    lastSeen: Date.now(),
  };
  loadConfig().devices.push(device);
  saveConfig();
  return { device, token };
}

export function removeDevice(id) {
  const cfg = loadConfig();
  cfg.devices = cfg.devices.filter((d) => d.id !== id);
  saveConfig();
}
