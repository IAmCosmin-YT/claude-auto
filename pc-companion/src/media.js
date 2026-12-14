// Media store: files Claude sends to the car (screenshots, gameplay clips, images, voice/audio).
// Every item is copied into the companion's data folder under a random id, and a car-friendly
// variant is produced with FFmpeg (videos: 640px H.264 baseline + AAC, faststart; images: a
// downscaled JPEG preview), so the head unit never has to decode a 4K capture.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { spawn } from 'node:child_process';
import { MEDIA_DIR, ensureDirs } from './config.js';

export const MIME = {
  '.png': 'image/png', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.webp': 'image/webp', '.gif': 'image/gif',
  '.mp4': 'video/mp4', '.webm': 'video/webm', '.mov': 'video/quicktime', '.mkv': 'video/x-matroska',
  '.mp3': 'audio/mpeg', '.m4a': 'audio/mp4', '.aac': 'audio/aac', '.wav': 'audio/wav', '.ogg': 'audio/ogg', '.opus': 'audio/ogg', '.flac': 'audio/flac',
};

export function kindOf(mime) {
  if (mime.startsWith('image/')) return 'image';
  if (mime.startsWith('video/')) return 'video';
  if (mime.startsWith('audio/')) return 'audio';
  return null;
}

const INDEX = () => path.join(MEDIA_DIR, 'index.json');
let index = null;
let indexMtime = 0;

function loadIndex() {
  ensureDirs();
  let mtime = 0;
  try { mtime = fs.statSync(INDEX()).mtimeMs; } catch { /* no index yet */ }
  if (index && mtime === indexMtime) return index;
  try { index = JSON.parse(fs.readFileSync(INDEX(), 'utf8')); } catch { index = index || {}; }
  indexMtime = mtime;
  return index;
}
function saveIndex() {
  fs.writeFileSync(INDEX(), JSON.stringify(index, null, 1));
  try { indexMtime = fs.statSync(INDEX()).mtimeMs; } catch { /* ignore */ }
}

export function ffmpegPath() { return process.env.FFMPEG_PATH || 'ffmpeg'; }

export function run(cmd, args, { timeoutMs = 120000 } = {}) {
  return new Promise((resolve, reject) => {
    const p = spawn(cmd, args, { windowsHide: true });
    let err = '';
    p.stderr.on('data', (d) => { err += d; if (err.length > 20000) err = err.slice(-10000); });
    p.stdout.on('data', () => {});
    const t = setTimeout(() => { p.kill('SIGKILL'); reject(new Error(`${path.basename(cmd)} timed out`)); }, timeoutMs);
    p.on('error', (e) => { clearTimeout(t); reject(e); });
    p.on('close', (code) => {
      clearTimeout(t);
      if (code === 0) resolve(err); else reject(new Error(`${path.basename(cmd)} exited ${code}: ${err.split('\n').slice(-4).join(' ')}`));
    });
  });
}

function probeDuration(file) {
  // `ffmpeg -i` with no output always exits non-zero, so read its stderr directly.
  return new Promise((resolve) => {
    const p = spawn(ffmpegPath(), ['-hide_banner', '-i', file], { windowsHide: true });
    let err = '';
    p.stderr.on('data', (d) => { err += d; });
    const t = setTimeout(() => p.kill('SIGKILL'), 15000);
    p.on('error', () => { clearTimeout(t); resolve(0); });
    p.on('close', () => {
      clearTimeout(t);
      const m = /Duration: (\d+):(\d+):(\d+(?:\.\d+)?)/.exec(err);
      resolve(m ? Math.round((+m[1] * 3600 + +m[2] * 60 + +m[3]) * 1000) : 0);
    });
  });
}

/**
 * Registers a file and prepares car variants. Returns the public descriptor sent to the app.
 */
export async function addMedia(srcPath, { caption = '', sessionId = '' } = {}) {
  loadIndex();
  const abs = path.resolve(srcPath);
  if (!fs.existsSync(abs) || !fs.statSync(abs).isFile()) throw new Error(`File not found: ${abs}`);
  const ext = path.extname(abs).toLowerCase();
  const mime = MIME[ext];
  const kind = mime && kindOf(mime);
  if (!kind) throw new Error(`Unsupported media type "${ext}". Supported: ${Object.keys(MIME).join(' ')}`);
  const size = fs.statSync(abs).size;
  if (size > 500 * 1024 * 1024) throw new Error('File is larger than 500 MB');

  const id = crypto.randomBytes(9).toString('base64url');
  const original = path.join(MEDIA_DIR, `${id}${ext}`);
  fs.copyFileSync(abs, original);

  const item = { id, kind, mime, ext, caption: String(caption).slice(0, 500), name: path.basename(abs), size, sessionId, createdAt: Date.now(), durationMs: 0, car: null, thumb: null };

  try {
    if (kind === 'video') {
      const car = path.join(MEDIA_DIR, `${id}.car.mp4`);
      await run(ffmpegPath(), ['-y', '-hide_banner', '-loglevel', 'error', '-i', original,
        '-vf', "scale='min(640,iw)':-2,fps=24", '-c:v', 'libx264', '-profile:v', 'baseline', '-level', '3.1',
        '-preset', 'veryfast', '-crf', '26', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-b:a', '96k', '-ac', '2',
        '-movflags', '+faststart', car], { timeoutMs: 300000 });
      item.car = path.basename(car);
      const thumb = path.join(MEDIA_DIR, `${id}.thumb.jpg`);
      await run(ffmpegPath(), ['-y', '-hide_banner', '-loglevel', 'error', '-ss', '0.5', '-i', car, '-frames:v', '1', '-vf', 'scale=480:-2', thumb]).catch(() =>
        run(ffmpegPath(), ['-y', '-hide_banner', '-loglevel', 'error', '-i', car, '-frames:v', '1', '-vf', 'scale=480:-2', thumb]));
      item.thumb = path.basename(thumb);
      item.durationMs = await probeDuration(car);
    } else if (kind === 'image') {
      const car = path.join(MEDIA_DIR, `${id}.car.jpg`);
      // GIF/WebP animations become their first frame for the car; the original stays downloadable.
      await run(ffmpegPath(), ['-y', '-hide_banner', '-loglevel', 'error', '-i', original, '-frames:v', '1',
        '-vf', "scale='min(1280,iw)':-2", '-q:v', '3', car]);
      item.car = path.basename(car);
      item.thumb = item.car;
    } else if (kind === 'audio') {
      const car = path.join(MEDIA_DIR, `${id}.car.m4a`);
      await run(ffmpegPath(), ['-y', '-hide_banner', '-loglevel', 'error', '-i', original, '-vn', '-c:a', 'aac', '-b:a', '128k', car]);
      item.car = path.basename(car);
      item.durationMs = await probeDuration(car);
    }
  } catch (e) {
    // Fall back to the original file when FFmpeg is missing or fails; the app can still try it.
    item.transcodeError = e.message;
  }

  index[id] = item;
  saveIndex();
  return describe(item);
}

export function describe(item) {
  return {
    id: item.id, kind: item.kind, mime: item.mime, caption: item.caption, name: item.name,
    size: item.size, durationMs: item.durationMs, createdAt: item.createdAt,
    url: `/media/${item.id}`, thumbUrl: item.thumb ? `/media/${item.id}?v=thumb` : null,
  };
}

export function getMedia(id) { return loadIndex()[id] || null; }

export function listMedia(sessionId) {
  return Object.values(loadIndex())
    .filter((m) => !sessionId || m.sessionId === sessionId)
    .sort((a, b) => b.createdAt - a.createdAt)
    .map(describe);
}

/** Resolves which file to serve: car variant by default, original with ?v=orig, thumbnail with ?v=thumb. */
export function mediaFile(item, variant) {
  let name;
  if (variant === 'thumb' && item.thumb) name = item.thumb;
  else if (variant === 'orig' || !item.car) name = `${item.id}${item.ext}`;
  else name = item.car;
  const file = path.join(MEDIA_DIR, name);
  const ext = path.extname(name).toLowerCase();
  return { file, mime: MIME[ext] || 'application/octet-stream' };
}
