// Phone-only remote desktop: streams the Windows desktop as JPEG frames and injects mouse/keyboard
// input through input-agent.ps1 (Win32 SendInput).
//
// Capture uses the Desktop Duplication API (FFmpeg ddagrab), which also sees fullscreen games and
// video players. Plain GDI capture (gdigrab) shows those frozen or black. If ddagrab is unavailable
// it falls back to gdigrab. When a fullscreen app switches display mode the duplication is lost;
// the stream restarts on its own.
// The server only routes these messages from sockets that identify as the phone app.
import { spawn } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { ffmpegPath } from './media.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const SOI = Buffer.from([0xff, 0xd8]);
const EOI = Buffer.from([0xff, 0xd9]);

export class RemoteDesktop {
  constructor({ onFrame, onInfo }) {
    this.onFrame = onFrame;
    this.onInfo = onInfo;
    this.viewers = new Set();
    this.ff = null;
    this.agent = null;
    this.opts = { fps: 12, width: 1280, quality: 7 };
    this.screen = null;
  }

  // ---- screen stream -------------------------------------------------------------------------

  addViewer(id, opts = {}) {
    this.viewers.add(id);
    const next = {
      fps: Math.max(2, Math.min(30, Number(opts.fps) || this.opts.fps)),
      width: Math.max(480, Math.min(1920, Number(opts.width) || this.opts.width)),
      quality: Math.max(2, Math.min(20, Number(opts.quality) || this.opts.quality)),
    };
    const changed = JSON.stringify(next) !== JSON.stringify(this.opts);
    this.opts = next;
    if (changed && this.ff) this.stopStream();
    this.startStream();
    this.ensureAgent();
    this.queryScreen();
  }

  removeViewer(id) {
    this.viewers.delete(id);
    if (this.viewers.size === 0) this.stopStream();
  }

  startStream() {
    if (this.ff || this.viewers.size === 0) return;
    const { fps, width, quality } = this.opts;
    const useDda = this.captureMode !== 'gdi';
    const enc = ['-c:v', 'mjpeg', '-q:v', String(quality), '-f', 'image2pipe', 'pipe:1'];
    const args = useDda
      ? ['-hide_banner', '-loglevel', 'verbose', '-f', 'lavfi', '-i', `ddagrab=output_idx=${this.outputIdx || 0}:framerate=${fps}:draw_mouse=1,hwdownload,format=bgra`,
        '-vf', `scale='min(${width},iw)':-2`, ...enc]
      : ['-hide_banner', '-loglevel', 'error', '-f', 'gdigrab', '-framerate', String(fps), '-draw_mouse', '1', '-i', 'desktop',
        '-vf', `scale='min(${width},iw)':-2`, ...enc];
    const ff = spawn(ffmpegPath(), args, { windowsHide: true });
    this.ff = ff;
    const started = Date.now();
    let frames = 0;
    let buf = Buffer.alloc(0);
    ff.stdout.on('data', (chunk) => {
      buf = buf.length ? Buffer.concat([buf, chunk]) : chunk;
      for (;;) {
        const s = buf.indexOf(SOI);
        if (s < 0) { buf = Buffer.alloc(0); break; }
        const e = buf.indexOf(EOI, s + 2);
        if (e < 0) { if (s > 0) buf = buf.subarray(s); break; }
        const frame = buf.subarray(s, e + 2);
        buf = buf.subarray(e + 2);
        frames++;
        this.onFrame(Buffer.from(frame));
      }
      if (buf.length > 8 * 1024 * 1024) buf = Buffer.alloc(0);
    });
    let err = '';
    ff.stderr.on('data', (d) => {
      err = (err + d).slice(-4000);
      // "Opened dxgi output 0 with dimensions 2560x1440": map phone taps onto that monitor.
      const m = /Opened dxgi output (\d+) with dimensions (\d+)x(\d+)/.exec(String(d));
      if (m) this.setCaptureSize(Number(m[2]), Number(m[3]));
    });
    ff.on('close', () => {
      if (this.ff !== ff) return; // stopped on purpose
      this.ff = null;
      if (this.viewers.size === 0) return;
      if (useDda && frames === 0 && Date.now() - started < 5000) {
        // Desktop Duplication not available here (old GPU driver, RDP session...): use GDI.
        this.captureMode = 'gdi';
        this.region = null;
        this.cmd({ op: 'region', x: 0, y: 0, w: 0, h: 0 });
        this.onInfo({ type: 'rc_notice', message: 'Using basic screen capture: fullscreen games may look frozen.' });
      }
      // Fullscreen mode switches, resolution changes, UAC prompts: restart and keep streaming.
      clearTimeout(this.restartTimer);
      this.restartTimer = setTimeout(() => this.startStream(), frames > 0 ? 300 : 1500);
    });
    ff.on('error', (e) => { this.onInfo({ type: 'rc_error', message: `Screen capture failed: ${e.message}` }); this.ff = null; });
  }

  /** Points input at the monitor being captured (the duplicated output), not the whole desktop. */
  setCaptureSize(w, h) {
    const mons = this.monitors || [];
    const mon = mons.find((m) => m.primary && m.w === w && m.h === h) || mons.find((m) => m.w === w && m.h === h);
    this.region = mon ? { x: mon.x, y: mon.y, w: mon.w, h: mon.h } : null;
    this.pendingSize = mon ? null : { w, h };
    if (mon) this.cmd({ op: 'region', ...this.region });
  }

  stopStream() {
    const ff = this.ff;
    this.ff = null;
    clearTimeout(this.restartTimer);
    if (ff) { try { ff.kill(); } catch { /* ignore */ } }
  }

  // ---- input ---------------------------------------------------------------------------------

  ensureAgent() {
    if (this.agent) return;
    const script = path.join(__dirname, 'input-agent.ps1');
    const p = spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', script], { windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] });
    this.agent = p;
    let out = '';
    p.stdout.on('data', (d) => {
      out += d;
      let i;
      while ((i = out.indexOf('\n')) >= 0) {
        const line = out.slice(0, i).trim(); out = out.slice(i + 1);
        if (!line) continue;
        try {
          const m = JSON.parse(line);
          if (m.screen) {
            this.screen = m.screen;
            this.monitors = Array.isArray(m.monitors) ? m.monitors : (m.monitors ? [m.monitors] : []);
            if (this.pendingSize) this.setCaptureSize(this.pendingSize.w, this.pendingSize.h);
            this.onInfo({ type: 'rc_screen', screen: this.region || m.screen });
          }
          if ('blocked' in m) this.onInfo({ type: 'rc_blocked', app: m.blocked });
          if (m.error) this.onInfo({ type: 'rc_error', message: m.error });
        } catch { /* ignore */ }
      }
    });
    p.stderr.on('data', () => {});
    p.on('close', () => { if (this.agent === p) this.agent = null; });
    // A new agent starts with no region: send it again.
    if (this.region) this.cmd({ op: 'region', ...this.region });
    p.on('error', () => { this.agent = null; });
  }

  queryScreen() { this.cmd({ op: 'screen' }); }

  cmd(c) {
    this.ensureAgent();
    try { this.agent.stdin.write(`${JSON.stringify(c)}\n`); } catch { /* agent restarting */ }
  }

  /** Validates a phone input message and forwards it to the agent. */
  input(m) {
    const num = (v) => (Number.isFinite(v) ? Math.max(0, Math.min(1, v)) : undefined);
    const button = ['left', 'right', 'middle'].includes(m.button) ? m.button : 'left';
    switch (m.op) {
      case 'move': return this.cmd({ op: 'move', x: num(m.x), y: num(m.y) });
      case 'rel': return this.cmd({ op: 'rel', dx: Math.max(-400, Math.min(400, m.dx | 0)), dy: Math.max(-400, Math.min(400, m.dy | 0)) });
      case 'down': case 'up': return this.cmd({ op: m.op, button, x: num(m.x), y: num(m.y) });
      case 'click': return this.cmd({ op: 'click', button, count: Math.max(1, Math.min(3, m.count | 0 || 1)), x: num(m.x), y: num(m.y) });
      case 'wheel': return this.cmd({ op: 'wheel', dy: Math.max(-2400, Math.min(2400, m.dy | 0)), dx: Math.max(-2400, Math.min(2400, m.dx | 0)) });
      case 'key': return this.cmd({ op: 'key', vk: m.vk & 0xff, down: !!m.down });
      case 'tap': return this.cmd({ op: 'tap', vk: m.vk & 0xff, mods: (Array.isArray(m.mods) ? m.mods : []).slice(0, 4).map((v) => v & 0xff) });
      case 'text': return this.cmd({ op: 'text', text: String(m.text || '').slice(0, 2000) });
      default: return undefined;
    }
  }

  shutdown() {
    this.stopStream();
    if (this.agent) { try { this.agent.kill(); } catch { /* ignore */ } this.agent = null; }
  }
}
