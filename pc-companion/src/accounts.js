// Claude Code accounts, models and project folders for the phone's pickers.
//
// Accounts: each extra account is a separate Claude Code config folder (CLAUDE_CONFIG_DIR) with
// its own login. Your user-level setup (settings, CLAUDE.md, skills, agents, commands, plugins,
// user MCP servers) is copied into it when it is created, so a team account works like your
// personal one. "Personal" is the normal ~/.claude. Switching sets CLAUDE_CONFIG_DIR for this
// process, which Claude Code sessions and the session list inherit.
import { spawn } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { query } from '@anthropic-ai/claude-agent-sdk';
import { loadConfig, updateConfig, DATA_DIR } from './config.js';

const HOME_CLAUDE = path.join(os.homedir(), '.claude');
const COPY_ITEMS = ['settings.json', 'CLAUDE.md', 'skills', 'agents', 'commands', 'plugins', 'output-styles'];

export function profiles() {
  const cfg = loadConfig();
  return [{ id: 'personal', name: 'Personal', configDir: '' }, ...(cfg.profiles || [])];
}

export function activeProfile() {
  const id = loadConfig().activeProfile || 'personal';
  return profiles().find((p) => p.id === id) || profiles()[0];
}

/** Points this process (and every Claude Code it starts) at the active account. */
export function applyProfileEnv() {
  const p = activeProfile();
  if (p.configDir) process.env.CLAUDE_CONFIG_DIR = p.configDir;
  else delete process.env.CLAUDE_CONFIG_DIR;
}

export function addProfile(name) {
  const id = crypto.randomBytes(4).toString('hex');
  const dir = path.join(DATA_DIR, 'accounts', id);
  fs.mkdirSync(dir, { recursive: true });
  for (const item of COPY_ITEMS) {
    const src = path.join(HOME_CLAUDE, item);
    if (fs.existsSync(src)) {
      try { fs.cpSync(src, path.join(dir, item), { recursive: true }); } catch { /* best effort */ }
    }
  }
  // User-level MCP servers live in ~/.claude.json; copy only that part (never the login).
  try {
    const user = JSON.parse(fs.readFileSync(path.join(os.homedir(), '.claude.json'), 'utf8'));
    if (user.mcpServers) fs.writeFileSync(path.join(dir, '.claude.json'), JSON.stringify({ mcpServers: user.mcpServers }, null, 2));
  } catch { /* none */ }
  const profile = { id, name: String(name || 'Team').slice(0, 40), configDir: dir };
  updateConfig({ profiles: [...(loadConfig().profiles || []), profile] });
  return profile;
}

export function removeProfile(id) {
  if (id === 'personal') return;
  const cfg = loadConfig();
  updateConfig({ profiles: (cfg.profiles || []).filter((p) => p.id !== id), activeProfile: cfg.activeProfile === id ? 'personal' : cfg.activeProfile });
}

/**
 * Opens a console window on the PC running Claude Code for that account; it asks to sign in
 * when the account has no login yet (type /login otherwise). Finish it at the PC or through
 * the phone's remote desktop.
 */
export function openLoginWindow(id) {
  const p = profiles().find((x) => x.id === id) || activeProfile();
  const env = { ...process.env };
  if (p.configDir) env.CLAUDE_CONFIG_DIR = p.configDir; else delete env.CLAUDE_CONFIG_DIR;
  const cwd = loadConfig().projectDir || os.homedir();
  spawn('cmd.exe', ['/c', 'start', `"Claude Code sign-in (${p.name.replace(/"/g, '')})"`, 'cmd', '/k', 'claude /login'], {
    cwd, env, detached: true, stdio: 'ignore', windowsVerbatimArguments: true,
  }).unref();
  return p;
}

// ---- models + account info (asked from Claude Code itself) -----------------------------------

const catalogCache = new Map(); // profile id -> { at, data }

export async function catalog(force = false) {
  const p = activeProfile();
  const hit = catalogCache.get(p.id);
  if (!force && hit && Date.now() - hit.at < 10 * 60 * 1000) return hit.data;
  const never = { async *[Symbol.asyncIterator]() { await new Promise(() => {}); } };
  const q = query({ prompt: never, options: { cwd: loadConfig().projectDir || os.homedir(), settingSources: ['user'] } });
  const timeout = new Promise((_, rej) => setTimeout(() => rej(new Error('Claude Code did not answer')), 30000));
  try {
    const [models, account] = await Promise.race([Promise.all([q.supportedModels(), q.accountInfo().catch(() => ({}))]), timeout]);
    const data = {
      models: models.map((m) => ({ value: m.value, name: m.displayName, description: m.description, efforts: m.supportedEffortLevels || [] })),
      account: { email: account.email || '', organization: account.organization || '', subscription: account.subscriptionType || '', provider: account.apiProvider || '' },
    };
    catalogCache.set(p.id, { at: Date.now(), data });
    return data;
  } finally {
    try { q.close?.(); } catch { /* ignore */ }
  }
}

export function forgetCatalog() { catalogCache.clear(); }

// ---- project folders ---------------------------------------------------------------------------

/** Lists sub-folders for the phone's folder picker (folders only, no file contents). */
export function listFolders(dir) {
  if (!dir) {
    // Drives, plus home.
    const drives = [];
    for (const l of 'CDEFGHIJKLMNOPQRSTUVWXYZ') { const d = `${l}:\\`; try { if (fs.existsSync(d)) drives.push({ name: d, path: d }); } catch { /* skip */ } }
    return { path: '', parent: null, folders: [{ name: 'Home', path: os.homedir() }, ...drives] };
  }
  const abs = path.resolve(dir);
  const entries = fs.readdirSync(abs, { withFileTypes: true })
    .filter((e) => e.isDirectory() && !e.name.startsWith('$') && !['System Volume Information', 'node_modules', '.git'].includes(e.name))
    .map((e) => ({ name: e.name, path: path.join(abs, e.name) }))
    .sort((a, b) => a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }));
  const parent = path.dirname(abs);
  return { path: abs, parent: parent === abs ? '' : parent, folders: entries.slice(0, 500) };
}

export function rememberProject(dir) {
  const cfg = loadConfig();
  const recent = [dir, ...(cfg.recentProjects || []).filter((d) => d !== dir)].slice(0, 8);
  updateConfig({ projectDir: dir, recentProjects: recent });
}
