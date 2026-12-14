// In-process MCP server exposed to Claude Code through the Agent SDK. These tools let Claude
// take screenshots, record short gameplay clips with FFmpeg and push any image / video / audio
// file to the driver's Android Auto screen.
import fs from 'node:fs';
import path from 'node:path';
import { z } from 'zod';
import { tool, createSdkMcpServer } from '@anthropic-ai/claude-agent-sdk';
import { addMedia, ffmpegPath, run } from './media.js';
import { MEDIA_DIR, loadConfig } from './config.js';

export const MCP_NAME = 'claude_auto';
export const toolId = (name) => `mcp__${MCP_NAME}__${name}`;

const text = (t) => ({ content: [{ type: 'text', text: t }] });
const fail = (t) => ({ content: [{ type: 'text', text: t }], isError: true });

const stamp = () => new Date().toISOString().replace(/[:.]/g, '-');

function gdigrabInput(windowTitle) {
  return windowTitle ? `title=${windowTitle}` : 'desktop';
}

async function listWindows() {
  const ps = 'Get-Process | Where-Object { $_.MainWindowTitle } | Select-Object -ExpandProperty MainWindowTitle';
  const out = await new Promise((resolve) => {
    import('node:child_process').then(({ execFile }) => execFile('powershell.exe', ['-NoProfile', '-Command', ps], { windowsHide: true }, (e, so) => resolve(e ? '' : so)));
  });
  return out.split(/\r?\n/).map((s) => s.trim()).filter(Boolean);
}

async function listAudioDevices() {
  const out = await run(ffmpegPath(), ['-hide_banner', '-list_devices', 'true', '-f', 'dshow', '-i', 'dummy'], { timeoutMs: 15000 }).catch((e) => e.message);
  return [...out.matchAll(/"([^"]+)" \(audio\)/g)].map((m) => m[1]);
}

/**
 * @param {{ onMedia: (descriptor) => void, getSessionId: () => string, onActivity: (activity, detail) => void }} hooks
 */
export function createCaptureServer(hooks) {
  const sendMedia = tool(
    'send_media',
    'Show an image, video or audio file on the driver\'s Android Auto screen and phone (PNG, JPEG, WebP, GIF, MP4, WebM, MOV, MP3, M4A, WAV, OGG). Use it to share screenshots, gameplay clips, generated art or voice messages. The file must exist on this PC.',
    { path: z.string().describe('Absolute path of the file on this PC'), caption: z.string().optional().describe('Short caption shown under the media') },
    async ({ path: p, caption }) => {
      try {
        const d = await addMedia(p, { caption: caption || '', sessionId: hooks.getSessionId() });
        hooks.onMedia(d);
        return text(`Sent ${d.kind} to the car display. [media:${d.id}]`);
      } catch (e) { return fail(`Could not send media: ${e.message}`); }
    },
  );

  const screenshot = tool(
    'take_screenshot',
    'Capture a screenshot of this Windows PC (whole desktop or one window by exact title) and show it on the driver\'s screen. Use list_capture_sources to find window titles.',
    { window_title: z.string().optional().describe('Exact window title; omit for the whole desktop'), caption: z.string().optional(), send: z.boolean().optional().describe('Send to the car (default true)') },
    async ({ window_title, caption, send = true }) => {
      hooks.onActivity('screenshot', window_title || 'Desktop');
      const out = path.join(MEDIA_DIR, `capture-${stamp()}.png`);
      try {
        await run(ffmpegPath(), ['-y', '-hide_banner', '-loglevel', 'error', '-f', 'gdigrab', '-i', gdigrabInput(window_title), '-frames:v', '1', out], { timeoutMs: 20000 });
      } catch (e) { return fail(`Screenshot failed: ${e.message}`); }
      if (!send) return text(`Screenshot saved to ${out}`);
      const d = await addMedia(out, { caption: caption || window_title || 'Screenshot', sessionId: hooks.getSessionId() });
      fs.rmSync(out, { force: true });
      hooks.onMedia(d);
      return text(`Screenshot captured and shown in the car. [media:${d.id}] Saved copy id ${d.id}.`);
    },
  );

  const recordClip = tool(
    'record_clip',
    'Record a short video clip (gameplay or any window) of this PC with FFmpeg and show it on the driver\'s screen. Start the game first, then call this. Max length is set in the companion config.',
    {
      seconds: z.number().min(1).max(120).describe('Clip length in seconds'),
      window_title: z.string().optional().describe('Exact window title to record; omit for the whole desktop'),
      caption: z.string().optional(),
      fps: z.number().min(10).max(60).optional(),
    },
    async ({ seconds, window_title, caption, fps = 30 }) => {
      const cfg = loadConfig();
      const secs = Math.min(seconds, cfg.maxClipSeconds || 30);
      hooks.onActivity('recording', `${secs}s ${window_title || 'desktop'}`);
      const out = path.join(MEDIA_DIR, `clip-${stamp()}.mp4`);
      const args = ['-y', '-hide_banner', '-loglevel', 'error', '-f', 'gdigrab', '-framerate', String(fps), '-draw_mouse', '1', '-i', gdigrabInput(window_title)];
      if (cfg.clipAudioDevice) args.push('-f', 'dshow', '-i', `audio=${cfg.clipAudioDevice}`);
      args.push('-t', String(secs), '-vf', 'pad=ceil(iw/2)*2:ceil(ih/2)*2', '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '23', '-pix_fmt', 'yuv420p');
      if (cfg.clipAudioDevice) args.push('-c:a', 'aac', '-b:a', '128k');
      args.push(out);
      try { await run(ffmpegPath(), args, { timeoutMs: (secs + 30) * 1000 }); } catch (e) { return fail(`Recording failed: ${e.message}`); }
      const d = await addMedia(out, { caption: caption || `${secs}s clip`, sessionId: hooks.getSessionId() });
      fs.rmSync(out, { force: true });
      hooks.onMedia(d);
      return text(`Recorded a ${secs}s clip and showed it in the car. [media:${d.id}]`);
    },
  );

  const sources = tool(
    'list_capture_sources',
    'List open window titles (for take_screenshot / record_clip) and DirectShow audio devices on this PC.',
    {},
    async () => {
      const [wins, audio] = await Promise.all([listWindows(), listAudioDevices()]);
      return text(`Windows:\n${wins.map((w) => `- ${w}`).join('\n') || '(none)'}\n\nAudio devices:\n${audio.map((a) => `- ${a}`).join('\n') || '(none)'}`);
    },
  );

  return createSdkMcpServer({ name: MCP_NAME, version: '1.0.0', tools: [sendMedia, screenshot, recordClip, sources] });
}

export { listWindows, listAudioDevices };
