// Bridge between the Android app and Claude Code, using the official Claude Agent SDK.
// The SDK runs the local Claude Code CLI with the user's own login (no API key needed), the
// user's settings, CLAUDE.md, skills, plugins and MCP servers, and persists sessions to
// ~/.claude/projects so conversations can be resumed from the car, the phone or the terminal.
import { EventEmitter } from 'node:events';
import crypto from 'node:crypto';
import { query, listSessions, getSessionMessages } from '@anthropic-ai/claude-agent-sdk';
import { loadConfig, updateConfig } from './config.js';
import { createCaptureServer, MCP_NAME } from './captureTools.js';
import { activityForTool, describeToolCall, spokenSummary } from './activity.js';
import { getMedia, describe as describeMedia } from './media.js';

const CAR_PROMPT = `
You are being driven remotely from "Claude Auto", an Android Auto dashboard in the user's car. The user speaks to you; your replies are shown on a small car display and the final reply is read aloud.
- Keep final replies short and spoken-friendly: lead with the outcome in 1-3 plain sentences, then any detail. Never put essential information only inside code blocks.
- Do the work autonomously; the user is driving and cannot read long diffs. Do not use AskUserQuestion: ask any question in plain text at the end of your reply.
- To show the user something, use the claude_auto MCP tools: take_screenshot, record_clip (gameplay clips via FFmpeg), list_capture_sources, and send_media for any existing image, video or audio file (including audio/voice messages you generate).
- When you finish a visible change to a game or app, offer or take a screenshot or short clip so the user can see it.`;

/** Async queue used as the SDK's streaming input. */
class InputQueue {
  constructor() { this.items = []; this.waiters = []; this.closed = false; }
  push(v) { if (this.closed) return; const w = this.waiters.shift(); if (w) w({ value: v, done: false }); else this.items.push(v); }
  close() { this.closed = true; for (const w of this.waiters.splice(0)) w({ value: undefined, done: true }); }
  [Symbol.asyncIterator]() {
    return {
      next: () => {
        if (this.items.length) return Promise.resolve({ value: this.items.shift(), done: false });
        if (this.closed) return Promise.resolve({ value: undefined, done: true });
        return new Promise((r) => this.waiters.push(r));
      },
      return: () => { this.close(); return Promise.resolve({ value: undefined, done: true }); },
    };
  }
}

const textOf = (content) => {
  if (typeof content === 'string') return content;
  if (!Array.isArray(content)) return '';
  return content.filter((b) => b && b.type === 'text').map((b) => b.text).join('\n');
};
const mediaIdsIn = (s) => [...String(s || '').matchAll(/\[media:([A-Za-z0-9_-]+)\]/g)].map((m) => m[1]);

export class ClaudeBridge extends EventEmitter {
  constructor() {
    super();
    this.sessionId = loadConfig().lastSessionId || '';
    this.q = null;
    this.input = null;
    this.busy = false;
    this.activity = { activity: 'idle', detail: '' };
    this.pending = new Map(); // requestId -> { resolve, toolName, summary, suggestions }
    this.clientCount = () => 0;
    this.textKeys = new Map(); // messageId -> number of text blocks seen (stream)
    this.lastAssistantText = '';
    this.turnStarted = 0;
    this.info = { model: '', claudeCodeVersion: '', tools: 0, mcpServers: [], apiKeySource: '' };
    this.authProblem = '';
  }

  status() {
    const cfg = loadConfig();
    return {
      sessionId: this.sessionId, busy: this.busy, activity: this.activity,
      projectDir: cfg.projectDir, permissionMode: cfg.permissionMode, model: cfg.model || this.info.model,
      modelSetting: cfg.model || '', effort: cfg.effort || '', profile: cfg.activeProfile || 'personal',
      info: this.info, authProblem: this.authProblem,
      pendingPermissions: [...this.pending.entries()].map(([requestId, p]) => ({ requestId, toolName: p.toolName, summary: p.summary })),
    };
  }

  setActivity(activity, detail = '', spoken = '') {
    this.activity = { activity, detail };
    this.emit('event', { type: 'state', activity, detail, spoken, busy: this.busy });
  }

  // ---- session lifecycle -------------------------------------------------------------------

  ensureQuery() {
    if (this.q) return;
    const cfg = loadConfig();
    if (!cfg.projectDir) throw new Error('No project folder is configured on the PC. Run the launcher and choose one.');
    this.input = new InputQueue();
    const abortController = new AbortController();
    this.abort = abortController;
    const capture = createCaptureServer({
      onMedia: (d) => this.emit('event', { type: 'media', media: d, sessionId: this.sessionId }),
      getSessionId: () => this.sessionId,
      onActivity: (a, d) => this.setActivity(a, d),
    });
    const options = {
      cwd: cfg.projectDir,
      settingSources: ['user', 'project', 'local'],
      systemPrompt: { type: 'preset', preset: 'claude_code', append: CAR_PROMPT },
      includePartialMessages: true,
      mcpServers: { [MCP_NAME]: capture },
      permissionMode: cfg.permissionMode || 'acceptEdits',
      disallowedTools: ['AskUserQuestion'],
      abortController,
      stderr: (d) => { if (process.env.CLAUDE_AUTO_DEBUG) process.stderr.write(`[claude] ${d}`); },
    };
    // "Never ask" approves every action before the callback runs, and the SDK warns about it.
    if (options.permissionMode !== 'bypassPermissions') options.canUseTool = (name, input, opts) => this.canUseTool(name, input, opts);
    if (cfg.model) options.model = cfg.model;
    if (cfg.effort) options.effort = cfg.effort;
    if (this.sessionId) options.resume = this.sessionId;
    this.q = query({ prompt: this.input, options });
    this.pump(this.q).catch(() => {});
  }

  async pump(q) {
    try {
      for await (const m of q) this.handle(m);
    } catch (e) {
      if (this.q === q) this.failTurn(e);
    } finally {
      if (this.q === q) { this.q = null; this.input = null; }
    }
  }

  closeQuery() {
    const q = this.q;
    this.q = null;
    if (this.input) this.input.close();
    this.input = null;
    for (const [, p] of this.pending) p.resolve({ behavior: 'deny', message: 'Session closed' });
    this.pending.clear();
    if (q) { try { q.close?.(); } catch { /* ignore */ } }
    this.busy = false;
  }

  async selectSession(sessionId) {
    this.closeQuery();
    this.sessionId = sessionId || '';
    updateConfig({ lastSessionId: this.sessionId });
    this.setActivity('idle');
    this.emit('event', { type: 'session', sessionId: this.sessionId });
    if (this.sessionId) this.emit('event', { type: 'history', sessionId: this.sessionId, messages: await this.history(this.sessionId) });
    else this.emit('event', { type: 'history', sessionId: '', messages: [] });
  }

  async restart() {
    // Applies changed settings (project folder, permission mode, model) to the next turn.
    this.closeQuery();
  }

  // ---- user actions ------------------------------------------------------------------------

  send(text) {
    const clean = String(text || '').trim();
    if (!clean) return;
    this.ensureQuery();
    const msg = { id: crypto.randomUUID(), role: 'user', text: clean, ts: Date.now() };
    this.emit('event', { type: 'message', message: msg });
    this.busy = true;
    this.turnStarted = Date.now();
    this.lastAssistantText = '';
    this.setActivity('thinking', '', '');
    this.input.push({ type: 'user', message: { role: 'user', content: clean }, parent_tool_use_id: null });
  }

  async interrupt() {
    if (!this.q) return;
    try { await this.q.interrupt(); } catch { /* not running */ }
  }

  respondPermission(requestId, allow, always) {
    const p = this.pending.get(requestId);
    if (!p) return false;
    this.pending.delete(requestId);
    if (allow) p.resolve({ behavior: 'allow', ...(always && p.suggestions ? { updatedPermissions: p.suggestions } : {}) });
    else p.resolve({ behavior: 'deny', message: 'The driver declined this action.' });
    this.emit('event', { type: 'permission_resolved', requestId, allow: !!allow });
    this.setActivity(this.busy ? 'thinking' : 'idle');
    return true;
  }

  canUseTool(toolName, input, { signal, suggestions } = {}) {
    if (toolName.startsWith(`mcp__${MCP_NAME}__`)) return Promise.resolve({ behavior: 'allow' });
    if (this.clientCount() === 0) {
      return Promise.resolve({ behavior: 'deny', message: 'No device is connected to approve this action. Continue without it or ask the user.' });
    }
    const requestId = crypto.randomUUID();
    const summary = describeToolCall(toolName, input);
    return new Promise((resolve) => {
      const timer = setTimeout(() => {
        if (this.pending.delete(requestId)) {
          resolve({ behavior: 'deny', message: 'No answer from the driver within 5 minutes.' });
          this.emit('event', { type: 'permission_resolved', requestId, allow: false });
        }
      }, 5 * 60 * 1000);
      this.pending.set(requestId, { resolve: (r) => { clearTimeout(timer); resolve(r); }, toolName, summary, suggestions });
      signal?.addEventListener?.('abort', () => {
        if (this.pending.delete(requestId)) { clearTimeout(timer); resolve({ behavior: 'deny', message: 'Cancelled' }); this.emit('event', { type: 'permission_resolved', requestId, allow: false }); }
      });
      this.setActivity('waiting', summary, 'I need your OK.');
      this.emit('event', { type: 'permission_request', requestId, toolName, summary });
    });
  }

  // ---- SDK message handling ----------------------------------------------------------------

  handle(m) {
    switch (m.type) {
      case 'system':
        if (m.subtype === 'init') {
          if (m.session_id && m.session_id !== this.sessionId) {
            this.sessionId = m.session_id;
            updateConfig({ lastSessionId: m.session_id });
            this.emit('event', { type: 'session', sessionId: m.session_id });
          }
          this.info = {
            model: m.model, claudeCodeVersion: m.claude_code_version, tools: (m.tools || []).length,
            mcpServers: (m.mcp_servers || []).map((s) => ({ name: s.name, status: s.status })),
            apiKeySource: m.apiKeySource, skills: (m.skills || []).length,
          };
          this.emit('event', { type: 'info', info: this.info });
        }
        return;
      case 'stream_event': return this.handleStream(m);
      case 'assistant': return this.handleAssistant(m);
      case 'user': return this.handleUser(m);
      case 'tool_progress':
        if (m.parent_tool_use_id) this.setActivity('agents', m.subagent_type || m.tool_name);
        return;
      case 'result': return this.handleResult(m);
      default: return undefined;
    }
  }

  handleStream(m) {
    const ev = m.event;
    if (!ev) return;
    if (m.parent_tool_use_id) return; // sub-agent chatter stays off the car screen
    if (ev.type === 'message_start') { this.curMsgId = ev.message?.id; this.textKeys.set(this.curMsgId, this.textKeys.get(this.curMsgId) || 0); return; }
    if (ev.type === 'content_block_start') {
      const b = ev.content_block || {};
      if (b.type === 'thinking' || b.type === 'redacted_thinking') this.setActivity('thinking');
      else if (b.type === 'tool_use') { const a = activityForTool(b.name, {}); this.setActivity(a.activity, a.detail); }
      else if (b.type === 'text') {
        const n = this.textKeys.get(this.curMsgId) || 0;
        this.textKeys.set(this.curMsgId, n + 1);
        this.curTextKey = `${this.curMsgId}:${n}`;
        this.setActivity('thinking', 'Writing');
      }
      return;
    }
    if (ev.type === 'content_block_delta' && ev.delta?.type === 'text_delta' && this.curTextKey) {
      this.emit('event', { type: 'delta', id: this.curTextKey, text: ev.delta.text });
    }
  }

  handleAssistant(m) {
    const msg = m.message || {};
    if (m.parent_tool_use_id) { this.setActivity('agents', 'Helper working'); return; }
    let textIndex = 0;
    const seen = this.assistantTextSeen || (this.assistantTextSeen = new Map());
    for (const b of msg.content || []) {
      if (b.type === 'text' && b.text?.trim()) {
        const base = seen.get(msg.id) || 0;
        const id = `${msg.id}:${base + textIndex}`;
        textIndex += 1;
        this.lastAssistantText = b.text;
        this.emit('event', { type: 'message', message: { id, role: 'assistant', text: b.text, ts: Date.now() } });
      } else if (b.type === 'tool_use') {
        const a = activityForTool(b.name, b.input || {});
        this.setActivity(a.activity, a.detail, a.spoken);
        this.emit('event', { type: 'message', message: { id: b.id, role: 'tool', toolName: b.name, activity: a.activity, text: describeToolCall(b.name, b.input || {}), ts: Date.now() } });
      }
    }
    seen.set(msg.id, (seen.get(msg.id) || 0) + textIndex);
    if (m.error) this.emit('event', { type: 'error', code: m.error, message: `Claude Code reported: ${m.error}` });
  }

  handleUser(m) {
    if (m.parent_tool_use_id) return;
    const content = m.message?.content;
    if (!Array.isArray(content)) return;
    for (const b of content) {
      if (b.type === 'tool_result' && b.is_error) {
        const t = textOf(b.content).slice(0, 300);
        this.emit('event', { type: 'message', message: { id: `${b.tool_use_id}:err`, role: 'tool', toolName: 'error', activity: 'error', text: t, ts: Date.now() } });
      }
    }
    if (this.busy) this.setActivity('thinking');
  }

  handleResult(m) {
    this.busy = false;
    const text = typeof m.result === 'string' ? m.result : '';
    const ok = m.subtype === 'success' && !m.is_error;
    if (/not logged in|\/login|invalid api key|authentication/i.test(text) && !ok) {
      this.authProblem = 'Claude Code is not signed in on the PC. On the PC, open a terminal, run "claude" and type /login.';
    } else if (ok) this.authProblem = '';
    const finalText = ok ? (this.lastAssistantText || text) : (text || (m.errors || []).join('; ') || m.subtype);
    const spoken = ok ? spokenSummary(finalText) : spokenSummary(this.authProblem || `Something went wrong. ${finalText}`);
    this.setActivity(ok ? 'done' : 'error', ok ? '' : finalText.slice(0, 120));
    this.emit('event', {
      type: 'turn_end', success: ok, text: finalText, spoken, durationMs: Date.now() - this.turnStarted,
      costUsd: m.total_cost_usd ?? null, numTurns: m.num_turns ?? null, authProblem: this.authProblem || undefined,
    });
  }

  failTurn(e) {
    const msg = e?.message || String(e);
    this.busy = false;
    if (/not logged in|\/login/i.test(msg)) this.authProblem = 'Claude Code is not signed in on the PC. On the PC, open a terminal, run "claude" and type /login.';
    this.setActivity('error', msg.slice(0, 120));
    this.emit('event', { type: 'turn_end', success: false, text: msg, spoken: spokenSummary(this.authProblem || `Claude Code stopped with an error. ${msg}`), durationMs: Date.now() - this.turnStarted, authProblem: this.authProblem || undefined });
  }

  // ---- history -----------------------------------------------------------------------------

  /** Chats in the current folder, or in every folder when [all] is true. */
  async sessions(limit = 30, all = false) {
    const cfg = loadConfig();
    const list = await listSessions({ dir: all ? undefined : (cfg.projectDir || undefined), limit, includeProgrammatic: true }).catch(() => []);
    return list.map((s) => ({
      sessionId: s.sessionId, title: s.customTitle || s.summary || s.firstPrompt || 'Untitled',
      lastModified: s.lastModified, gitBranch: s.gitBranch || '', cwd: s.cwd || '',
    }));
  }

  /** Converts a stored Claude Code transcript into the simplified messages the app renders. */
  async history(sessionId) {
    const cfg = loadConfig();
    let raw = [];
    try { raw = await getSessionMessages(sessionId, { dir: cfg.projectDir || undefined }); } catch { return []; }
    const out = [];
    for (const r of raw) {
      if (r.parent_tool_use_id) continue;
      const msg = r.message || {};
      const content = msg.content;
      if (r.type === 'user') {
        if (typeof content === 'string') { if (!content.startsWith('<')) out.push({ id: r.uuid, role: 'user', text: content }); continue; }
        for (const b of content || []) {
          if (b.type === 'text' && b.text && !b.text.startsWith('<')) out.push({ id: `${r.uuid}:t`, role: 'user', text: b.text });
          if (b.type === 'tool_result') {
            for (const id of mediaIdsIn(textOf(b.content))) {
              const item = getMedia(id);
              if (item) out.push({ id: `${r.uuid}:${id}`, role: 'assistant', text: item.caption || '', media: [describeMedia(item)] });
            }
          }
        }
      } else if (r.type === 'assistant') {
        let i = 0;
        for (const b of content || []) {
          if (b.type === 'text' && b.text?.trim()) out.push({ id: `${msg.id || r.uuid}:${i++}`, role: 'assistant', text: b.text });
          else if (b.type === 'tool_use') {
            const a = activityForTool(b.name, b.input || {});
            out.push({ id: b.id, role: 'tool', toolName: b.name, activity: a.activity, text: describeToolCall(b.name, b.input || {}) });
          }
        }
      }
    }
    return out.slice(-200);
  }
}
