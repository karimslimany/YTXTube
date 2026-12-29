import 'dotenv/config';
import express from 'express';
import helmet from 'helmet';
import rateLimit from 'express-rate-limit';
import { spawn } from 'node:child_process';
import { lookup } from 'node:dns/promises';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { createServer as createViteServer } from 'vite';
import {
  buildYouTubeAuthHeaders,
  fetchHomeFeed,
  fetchMusicFeed,
  fetchShortsFeed,
  fetchSyncedLyrics,
  fetchVideoDetails,
  fetchYouTubeSubscriptions,
  isAllowedGoogleVideoUrl,
  resolveVideoStreams,
  searchYouTube,
  verifyYouTubeCookieSession,
  type YouTubeAuthSession,
} from './server/youtube.ts';
import type { DownloadJob, FeedCategory } from './src/types.ts';
import { buildCleanDownloadFilename, isValidYouTubeId } from './src/utils/formatters.ts';

const PORT = 3000;
const DOWNLOAD_DIR = path.resolve('/tmp/ytxtube-downloads');
fs.mkdirSync(DOWNLOAD_DIR, { recursive: true });

// Sessions hold YouTube cookies: keep them AES-256-GCM encrypted at rest
// (key from SESSION_SECRET, else ephemeral per-boot) with a hard TTL, so a
// memory dump or a leaked token has a bounded lifetime.
const SESSION_TTL_MS = 12 * 60 * 60 * 1000;
const sessionKey = crypto.createHash('sha256')
  .update(process.env.SESSION_SECRET || crypto.randomBytes(32))
  .digest();
interface StoredSession { sealed: string; expiresAt: number }
const authSessions = new Map<string, StoredSession>();

function sealSession(session: YouTubeAuthSession): string {
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', sessionKey, iv);
  const body = Buffer.concat([cipher.update(JSON.stringify(session), 'utf8'), cipher.final()]);
  return Buffer.concat([iv, cipher.getAuthTag(), body]).toString('base64url');
}
function openSession(sealed: string): YouTubeAuthSession | null {
  try {
    const raw = Buffer.from(sealed, 'base64url');
    const decipher = crypto.createDecipheriv('aes-256-gcm', sessionKey, raw.subarray(0, 12));
    decipher.setAuthTag(raw.subarray(12, 28));
    return JSON.parse(Buffer.concat([decipher.update(raw.subarray(28)), decipher.final()]).toString('utf8'));
  } catch { return null; }
}
function putSession(token: string, session: YouTubeAuthSession): void {
  authSessions.set(token, { sealed: sealSession(session), expiresAt: Date.now() + SESSION_TTL_MS });
}
function readSession(token: string): YouTubeAuthSession | null {
  const stored = authSessions.get(token);
  if (!stored) return null;
  if (stored.expiresAt < Date.now()) { authSessions.delete(token); return null; }
  return openSession(stored.sealed);
}
setInterval(() => {
  const now = Date.now();
  for (const [token, s] of authSessions) if (s.expiresAt < now) authSessions.delete(token);
}, 10 * 60 * 1000).unref();

// Short-lived signed stream tokens replace ?st=<session token> in URLs the
// <video> element loads: the session token itself never appears in a URL.
function signStreamToken(sessionToken: string, videoId: string): string {
  const payload = Buffer.from(JSON.stringify({
    v: videoId, exp: Date.now() + 30 * 60 * 1000, s: sealSessionToken(sessionToken),
  })).toString('base64url');
  const sig = crypto.createHmac('sha256', sessionKey).update(payload).digest('base64url');
  return `${payload}.${sig}`;
}
function sealSessionToken(token: string): string {
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', sessionKey, iv);
  const body = Buffer.concat([cipher.update(token, 'utf8'), cipher.final()]);
  return Buffer.concat([iv, cipher.getAuthTag(), body]).toString('base64url');
}
function verifyStreamToken(raw: string, videoId: string): YouTubeAuthSession | null {
  const [payload, sig] = raw.split('.');
  if (!payload || !sig) return null;
  const expected = crypto.createHmac('sha256', sessionKey).update(payload).digest('base64url');
  if (sig.length !== expected.length || !crypto.timingSafeEqual(Buffer.from(sig), Buffer.from(expected))) return null;
  try {
    const data = JSON.parse(Buffer.from(payload, 'base64url').toString('utf8'));
    if (data.v !== videoId || data.exp < Date.now()) return null;
    const sealed = Buffer.from(String(data.s), 'base64url');
    const decipher = crypto.createDecipheriv('aes-256-gcm', sessionKey, sealed.subarray(0, 12));
    decipher.setAuthTag(sealed.subarray(12, 28));
    const token = Buffer.concat([decipher.update(sealed.subarray(28)), decipher.final()]).toString('utf8');
    return readSession(token);
  } catch { return null; }
}

const downloadJobs = new Map<string, DownloadJob>();
const jobFilePaths = new Map<string, string>();
const jobAbortControllers = new Map<string, AbortController>();

function bearerToken(req: express.Request): string {
  const auth = req.headers.authorization;
  return typeof auth === 'string' && auth.startsWith('Bearer ') ? auth.slice(7).trim() : '';
}
function getSessionFromReq(req: express.Request): YouTubeAuthSession | null {
  // Bearer header only: session tokens are never accepted from the URL.
  const token = bearerToken(req);
  return token ? readSession(token) : null;
}
// Download-job ownership: the signed-in session token when present, else a
// random per-browser client id the frontend stores locally. Jobs are only
// ever listed/downloaded/deleted by their owner.
function ownerKey(req: express.Request): string {
  const token = bearerToken(req);
  if (token) return 's:' + crypto.createHash('sha256').update(token).digest('hex');
  const clientId = String(req.headers['x-client-id'] || '').trim();
  if (/^[a-zA-Z0-9-]{16,64}$/.test(clientId)) return 'c:' + clientId;
  return '';
}
const jobOwners = new Map<string, string>();
function signFileToken(jobId: string): string {
  const payload = Buffer.from(JSON.stringify({ j: jobId, exp: Date.now() + 60 * 60 * 1000 })).toString('base64url');
  return payload + '.' + crypto.createHmac('sha256', sessionKey).update(payload).digest('base64url');
}
function verifyFileToken(raw: string, jobId: string): boolean {
  const [payload, sig] = raw.split('.');
  if (!payload || !sig) return false;
  const expected = crypto.createHmac('sha256', sessionKey).update(payload).digest('base64url');
  if (sig.length !== expected.length || !crypto.timingSafeEqual(Buffer.from(sig), Buffer.from(expected))) return false;
  try {
    const data = JSON.parse(Buffer.from(payload, 'base64url').toString('utf8'));
    return data.j === jobId && data.exp >= Date.now();
  } catch { return false; }
}

function safeJoinDownloadDir(filename: string): string {
  const safeBase = path.basename(filename);
  const resolved = path.resolve(DOWNLOAD_DIR, safeBase);
  if (!resolved.startsWith(DOWNLOAD_DIR + path.sep)) {
    throw new Error('Invalid download path');
  }
  return resolved;
}

async function downloadStreamToFile(
  url: string,
  destPath: string,
  signal: AbortSignal,
  onBytes: (chunkLen: number) => void,
  session?: YouTubeAuthSession | null
): Promise<number> {
  if (!isAllowedGoogleVideoUrl(url)) {
    throw new Error('Disallowed stream host');
  }

  const res = await fetch(url, {
    headers: {
      'User-Agent':
        'com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip',
      ...(session ? buildYouTubeAuthHeaders(session) : {}),
    },
    signal,
  });

  if (!res.ok || !res.body) {
    throw new Error(`Stream fetch failed (${res.status})`);
  }

  let written = 0;
  const fileStream = fs.createWriteStream(destPath);
  const nodeReadable = Readable.fromWeb(res.body as unknown as import('node:stream/web').ReadableStream);
  nodeReadable.on('data', (chunk: Buffer) => {
    written += chunk.length;
    onBytes(chunk.length);
  });

  await pipeline(nodeReadable, fileStream);
  return written;
}

function runFfmpegMux(videoPath: string, audioPath: string, outPath: string, signal: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    const args = ['-y', '-i', videoPath, '-i', audioPath, '-c', 'copy', '-movflags', '+faststart', outPath];
    const proc = spawn('ffmpeg', args, { shell: false, stdio: 'ignore' });
    const onAbort = () => {
      proc.kill('SIGTERM');
      reject(new Error('Cancelled'));
    };
    signal.addEventListener('abort', onAbort, { once: true });
    proc.on('error', (err) => {
      signal.removeEventListener('abort', onAbort);
      reject(err);
    });
    proc.on('close', (code) => {
      signal.removeEventListener('abort', onAbort);
      if (code === 0) resolve();
      else reject(new Error(`ffmpeg exited with code ${code}`));
    });
  });
}

async function executeDownloadJob(
  job: DownloadJob,
  itag: number,
  audioItag?: number,
  session?: YouTubeAuthSession | null
): Promise<void> {
  const controller = new AbortController();
  jobAbortControllers.set(job.id, controller);

  const tmpVideoPath = safeJoinDownloadDir(`${job.id}.video.tmp`);
  const tmpAudioPath = safeJoinDownloadDir(`${job.id}.audio.tmp`);
  const ext = job.container.toLowerCase();
  const finalPath = safeJoinDownloadDir(`${job.id}.${ext}`);

  try {
    job.status = 'fetching';
    job.statusDetail = 'Resolving high-speed YouTube streams...';
    const streams = await resolveVideoStreams(job.videoId, undefined, session);
    const primary = streams.urlsByItag.get(itag);
    if (!primary) {
      throw new Error('Selected stream expired or requires Google/YouTube Sign-In on cloud hosts.');
    }

    const secondary = audioItag && audioItag !== itag ? streams.urlsByItag.get(audioItag) : undefined;
    const totalExpected =
      (primary.contentLength || job.totalBytes || 12_000_000) + (secondary?.contentLength || 0);
    job.totalBytes = totalExpected;
    job.status = 'downloading';
    job.statusDetail = secondary ? 'Downloading video & audio tracks...' : 'Downloading media...';

    let downloadedSoFar = 0;
    const trackBytes = (delta: number) => {
      downloadedSoFar += delta;
      job.downloadedBytes = downloadedSoFar;
      const maxDownloadPct = secondary ? 86 : 96;
      job.progress = Math.min(maxDownloadPct, Math.round((downloadedSoFar / Math.max(totalExpected, 1)) * maxDownloadPct));
    };

    if (secondary) {
      await downloadStreamToFile(primary.url, tmpVideoPath, controller.signal, trackBytes, session);
      await downloadStreamToFile(secondary.url, tmpAudioPath, controller.signal, trackBytes, session);

      job.status = 'muxing';
      job.progress = 92;
      job.statusDetail = 'Combining video and audio...';

      await runFfmpegMux(tmpVideoPath, tmpAudioPath, finalPath, controller.signal);
      fs.rmSync(tmpVideoPath, { force: true });
      fs.rmSync(tmpAudioPath, { force: true });
    } else {
      await downloadStreamToFile(primary.url, finalPath, controller.signal, trackBytes, session);
    }

    const stat = fs.statSync(finalPath);
    job.totalBytes = stat.size;
    job.downloadedBytes = stat.size;
    job.progress = 100;
    job.status = 'completed';
    job.statusDetail = 'Ready to play or save to PC';
    jobFilePaths.set(job.id, finalPath);
  } catch (err) {
    fs.rmSync(tmpVideoPath, { force: true });
    fs.rmSync(tmpAudioPath, { force: true });
    fs.rmSync(finalPath, { force: true });
    job.status = 'error';
    job.error = err instanceof Error ? err.message : 'Download failed';
    job.statusDetail = job.error;
  } finally {
    jobAbortControllers.delete(job.id);
  }
}

async function startServer() {
  const app = express();
  app.disable('x-powered-by');
  app.use(helmet({ contentSecurityPolicy: false, crossOriginEmbedderPolicy: false }));
  app.use(express.json({ limit: '1mb' }));
  app.use('/api/', rateLimit({ windowMs: 60_000, limit: 240, standardHeaders: 'draft-8', legacyHeaders: false }));
  app.use('/api/account/', rateLimit({ windowMs: 15 * 60_000, limit: 30, standardHeaders: 'draft-8', legacyHeaders: false }));
  app.use('/api/downloads', rateLimit({ windowMs: 60_000, limit: 60, standardHeaders: 'draft-8', legacyHeaders: false }));

  app.get('/api/health', (_req, res) => {
    res.json({ ok: true, app: 'YTXTube Desktop', version: '2.2.0' });
  });

  app.post('/api/account/connect-youtube', async (req, res) => {
    const body = req.body as { cookieHeader?: string };
    const cookieHeader = String(body.cookieHeader || '').trim();
    if (cookieHeader.length < 16 || cookieHeader.length > 16_000) {
      res.status(400).json({ error: 'Please paste a valid YouTube Cookie header containing SAPISID.' });
      return;
    }
    try {
      const session = await verifyYouTubeCookieSession(cookieHeader);
      const token = crypto.randomBytes(24).toString('hex');
      putSession(token, session);
      const subscriptions = await fetchYouTubeSubscriptions(session);
      res.json({ token, profile: session.profile, subscriptions });
    } catch (err) {
      res.status(401).json({
        error: err instanceof Error ? err.message : 'Could not verify YouTube account session.',
      });
    }
  });

  app.post('/api/account/disconnect', (req, res) => {
    const auth = req.headers.authorization;
    if (typeof auth === 'string' && auth.startsWith('Bearer ')) {
      authSessions.delete(auth.slice(7).trim());
    }
    res.json({ ok: true });
  });

  app.get('/api/feed', async (req, res) => {
    const rawCat = String(req.query.category || 'all').toLowerCase();
    const validCategories: FeedCategory[] = ['all', 'today', 'videos', 'music', 'gaming', 'tech', 'subscribed'];
    const category = validCategories.includes(rawCat as FeedCategory) ? (rawCat as FeedCategory) : 'all';
    const session = getSessionFromReq(req);
    try {
      const items = await fetchHomeFeed(category, session);
      res.json({ category, items });
    } catch (err) {
      res.status(500).json({ error: err instanceof Error ? err.message : 'Failed to load feed' });
    }
  });

  app.get('/api/search', async (req, res) => {
    const q = String(req.query.q || '').trim().slice(0, 160);
    if (!q) {
      res.json({ query: '', items: [] });
      return;
    }
    const session = getSessionFromReq(req);
    try {
      const items = await searchYouTube(q, 24, false, session);
      res.json({ query: q, items });
    } catch (err) {
      res.status(500).json({ error: err instanceof Error ? err.message : 'Search failed' });
    }
  });

  app.get('/api/shorts', async (req, res) => {
    const seed = Number.parseInt(String(req.query.seed || '0'), 10) || 0;
    const session = getSessionFromReq(req);
    try {
      const items = await fetchShortsFeed(seed, session);
      res.json({ seed, items });
    } catch (err) {
      res.status(500).json({ error: err instanceof Error ? err.message : 'Failed to load Shorts' });
    }
  });

  app.get('/api/music', async (req, res) => {
    const q = String(req.query.q || '').trim().slice(0, 120);
    const session = getSessionFromReq(req);
    try {
      const items = await fetchMusicFeed(q, session);
      res.json({ query: q, items });
    } catch (err) {
      res.status(500).json({ error: err instanceof Error ? err.message : 'Failed to load Music' });
    }
  });

  app.get('/api/video/:id', async (req, res) => {
    const { id } = req.params;
    if (!isValidYouTubeId(id)) {
      res.status(400).json({ error: 'Invalid YouTube video ID' });
      return;
    }
    const session = getSessionFromReq(req);
    try {
      const details = await fetchVideoDetails(id, session);

      const token = bearerToken(req);
      if (token && session) {
        const sig = encodeURIComponent(signStreamToken(token, id));
        if (details.playableStreamUrl) details.playableStreamUrl += `&sig=${sig}`;
        if (details.audioStreamUrl) details.audioStreamUrl += `&sig=${sig}`;
      }
      res.json(details);
    } catch (err) {
      res.status(502).json({ error: err instanceof Error ? err.message : 'Failed to load video details' });
    }
  });

  app.get('/api/lyrics', async (req, res) => {
    const title = String(req.query.title || '').trim().slice(0, 160);
    const artist = String(req.query.artist || '').trim().slice(0, 120);
    if (!title) {
      res.status(400).json({ error: 'Title is required' });
      return;
    }
    const lyrics = await fetchSyncedLyrics(title, artist);
    res.json(lyrics);
  });

  app.get('/api/stream', async (req, res) => {
    const videoId = String(req.query.videoId || '');
    const itag = Number.parseInt(String(req.query.itag || ''), 10);
    if (!isValidYouTubeId(videoId) || !Number.isInteger(itag) || itag <= 0) {
      res.status(400).json({ error: 'Invalid stream parameters' });
      return;
    }
    const session = getSessionFromReq(req)
      || (typeof req.query.sig === 'string' ? verifyStreamToken(req.query.sig, videoId) : null);

    try {
      const streams = await resolveVideoStreams(videoId, undefined, session);
      const entry = streams.urlsByItag.get(itag);
      if (!entry || !isAllowedGoogleVideoUrl(entry.url)) {
        res.status(404).json({ error: 'Stream format unavailable' });
        return;
      }

      const headers: Record<string, string> = {
        'User-Agent':
          'com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip',
        ...(session ? buildYouTubeAuthHeaders(session) : {}),
      };
      if (typeof req.headers.range === 'string' && /^bytes=\d*-\d*$/.test(req.headers.range)) {
        headers.Range = req.headers.range;
      }

      const upstream = await fetch(entry.url, { headers });
      if (!upstream.ok && upstream.status !== 206) {
        res.status(upstream.status).json({ error: 'Upstream stream error' });
        return;
      }

      res.status(upstream.status);
      const contentType = upstream.headers.get('content-type') || entry.mimeType.split(';')[0] || 'video/mp4';
      res.setHeader('Content-Type', contentType);
      res.setHeader('Accept-Ranges', 'bytes');
      const contentLength = upstream.headers.get('content-length');
      if (contentLength) res.setHeader('Content-Length', contentLength);
      const contentRange = upstream.headers.get('content-range');
      if (contentRange) res.setHeader('Content-Range', contentRange);

      if (upstream.body) {
        const readable = Readable.fromWeb(upstream.body as unknown as import('node:stream/web').ReadableStream);
        readable.on('error', () => {
          if (!res.headersSent) res.end();
        });
        req.on('close', () => {
          readable.destroy();
        });
        readable.pipe(res);
      } else {
        res.end();
      }
    } catch (err) {
      if (!res.headersSent) {
        res.status(502).json({ error: err instanceof Error ? err.message : 'Stream proxy failed' });
      }
    }
  });

  app.get('/api/downloads', (req, res) => {
    const owner = ownerKey(req);
    const jobs = Array.from(downloadJobs.values())
      .filter((job) => owner && jobOwners.get(job.id) === owner)
      .sort((a, b) => b.createdAt - a.createdAt)
      .map((job) => ({ ...job, fileUrl: `/api/downloads/${job.id}/file?ft=${encodeURIComponent(signFileToken(job.id))}` }));
    res.json({ jobs });
  });

  app.post('/api/downloads', async (req, res) => {
    const session = getSessionFromReq(req);
    const body = req.body as {
      videoId?: string;
      title?: string;
      channel?: string;
      thumbnail?: string;
      durationText?: string;
      itag?: number;
      audioItag?: number;
      qualityLabel?: string;
      container?: string;
      estimatedBytes?: number;
      mediaType?: 'video' | 'music';
    };

    const videoId = String(body.videoId || '');
    const itag = Number(body.itag);
    if (!isValidYouTubeId(videoId) || !Number.isInteger(itag) || itag <= 0) {
      res.status(400).json({ error: 'Valid videoId and itag are required' });
      return;
    }

    const rawContainer = String(body.container || 'MP4').toUpperCase();
    const container = ['MP4', 'WEBM', 'M4A'].includes(rawContainer) ? rawContainer : 'MP4';
    const mediaType = body.mediaType === 'music' || container === 'M4A' ? 'music' : 'video';
    const rawTitle = String(body.title || `YTXTube-${videoId}`);
    const qualityLabel = String(body.qualityLabel || '720p').slice(0, 24);
    const id = crypto.randomUUID();

    const job: DownloadJob = {
      id,
      videoId,
      title: String(body.title || 'YouTube Video').slice(0, 140),
      channel: String(body.channel || 'YouTube').slice(0, 80),
      thumbnail: String(body.thumbnail || `https://i.ytimg.com/vi/${videoId}/hqdefault.jpg`),
      durationText: String(body.durationText || '0:00'),
      qualityLabel,
      container: container === 'WEBM' ? 'WebM' : container,
      mediaType,
      status: 'queued',
      progress: 4,
      downloadedBytes: 0,
      totalBytes: Number(body.estimatedBytes || 0),
      statusDetail: 'Preparing download...',
      fileName: buildCleanDownloadFilename(rawTitle, container.toLowerCase()),
      createdAt: Date.now(),
    };

    downloadJobs.set(id, job);
    jobOwners.set(id, ownerKey(req));
    const audioItag = typeof body.audioItag === 'number' && Number.isInteger(body.audioItag) ? body.audioItag : undefined;
    void executeDownloadJob(job, itag, audioItag, session);

    res.status(201).json({ job });
  });

  app.get('/api/downloads/:jobId/file', (req, res) => {
    const jobId = req.params.jobId;
    if (!/^[a-f0-9-]{36}$/i.test(jobId)) {
      res.status(400).json({ error: 'Invalid job ID' });
      return;
    }
    const job = downloadJobs.get(jobId);
    const owner = ownerKey(req);
    const fileToken = typeof req.query.ft === 'string' ? req.query.ft : '';
    if (!job || !(owner && jobOwners.get(jobId) === owner) && !verifyFileToken(fileToken, jobId)) {
      res.status(404).json({ error: 'Downloaded file not found' });
      return;
    }
    const filePath = jobFilePaths.get(jobId);
    if (!job || !filePath || !fs.existsSync(filePath)) {
      res.status(404).json({ error: 'Downloaded file not found' });
      return;
    }

    const mode = req.query.mode === 'inline' ? 'inline' : 'attachment';
    const stat = fs.statSync(filePath);
    const mime =
      job.container.toLowerCase() === 'm4a'
        ? 'audio/mp4'
        : job.container.toLowerCase() === 'webm'
          ? 'video/webm'
          : 'video/mp4';

    res.setHeader('Content-Type', mime);
    res.setHeader('Accept-Ranges', 'bytes');
    if (mode === 'attachment') {
      res.setHeader('Content-Disposition', `attachment; filename="${job.fileName.replace(/"/g, '')}"`);
    }

    const range = req.headers.range;
    if (range && /^bytes=\d*-\d*$/.test(range)) {
      const [startStr, endStr] = range.replace('bytes=', '').split('-');
      const start = startStr ? Number.parseInt(startStr, 10) : 0;
      const end = endStr ? Math.min(Number.parseInt(endStr, 10), stat.size - 1) : stat.size - 1;
      res.status(206);
      res.setHeader('Content-Range', `bytes ${start}-${end}/${stat.size}`);
      res.setHeader('Content-Length', String(end - start + 1));
      fs.createReadStream(filePath, { start, end }).pipe(res);
    } else {
      res.setHeader('Content-Length', String(stat.size));
      fs.createReadStream(filePath).pipe(res);
    }
  });

  app.delete('/api/downloads/:jobId', (req, res) => {
    const jobId = req.params.jobId;
    if (!/^[a-f0-9-]{36}$/i.test(jobId)) {
      res.status(400).json({ error: 'Invalid job ID' });
      return;
    }
    const owner = ownerKey(req);
    if (!owner || jobOwners.get(jobId) !== owner) {
      res.status(404).json({ error: 'Download job not found' });
      return;
    }
    const controller = jobAbortControllers.get(jobId);
    if (controller) controller.abort();

    const filePath = jobFilePaths.get(jobId);
    if (filePath && filePath.startsWith(DOWNLOAD_DIR + path.sep)) {
      fs.rmSync(filePath, { force: true });
    }
    jobFilePaths.delete(jobId);
    downloadJobs.delete(jobId);
    jobOwners.delete(jobId);
    res.json({ ok: true });
  });

  const ALLOWED_DOWNLOAD_EXTS = new Set(['mp4', 'webm', 'm4a', 'mp3']);
  const ALLOWED_PIPED_HOSTS = new Set([
    'pipedproxy.kavin.rocks',
    'pipedproxy-ams.kavin.rocks',
    'pipedproxy-fra.kavin.rocks',
    'pipedproxy-sin.kavin.rocks',
    'proxy.piped.private.coffee',
  ]);

  function isPrivateIp(ip: string): boolean {
    const clean = ip.replace(/^\[|\]$/g, '').toLowerCase();
    if (clean === '::1' || clean.startsWith('fc') || clean.startsWith('fd') || clean.startsWith('fe80:')) {
      return true;
    }
    const v4 = clean.startsWith('::ffff:') ? clean.slice(7) : clean;
    const parts = v4.split('.').map(Number);
    if (parts.length !== 4 || parts.some((n) => Number.isNaN(n) || n < 0 || n > 255)) return false;
    const [a, b] = parts;
    return (
      a === 0 ||
      a === 10 ||
      a === 127 ||
      (a === 169 && b === 254) ||
      (a === 172 && b >= 16 && b <= 31) ||
      (a === 192 && b === 168)
    );
  }

  async function isAllowedDownloadUrl(u: URL): Promise<boolean> {
    if (u.protocol !== 'https:' || u.username || u.password) return false;
    if (u.port !== '' && u.port !== '443') return false;
    const host = u.hostname.toLowerCase();
    const hostAllowed =
      /^[a-z0-9.-]+\.savetube\.(vip|su|me)$/i.test(host) ||
      ALLOWED_PIPED_HOSTS.has(host);
    if (!hostAllowed) return false;
    try {
      const addrs = await lookup(host, { all: true });
      return addrs.length > 0 && addrs.every((entry) => !isPrivateIp(entry.address));
    } catch {
      return false;
    }
  }

  app.get('/api/proxy-download', async (req, res) => {
    const rawUrl = String(req.query.url || '').trim();
    const rawFilename = String(req.query.filename || 'video.mp4').trim();
    let parsedUrl: URL;
    try {
      parsedUrl = new URL(rawUrl);
    } catch {
      res.status(400).json({ error: 'Invalid URL' });
      return;
    }
    if (!(await isAllowedDownloadUrl(parsedUrl))) {
      res.status(403).json({ error: 'Disallowed download host' });
      return;
    }

    const extMatch = rawFilename.match(/\.([a-z0-9]{2,5})$/i);
    const candidateExt = extMatch ? extMatch[1].toLowerCase() : 'mp4';
    const ext = ALLOWED_DOWNLOAD_EXTS.has(candidateExt) ? candidateExt : 'mp4';
    const baseTitle = extMatch ? rawFilename.slice(0, -extMatch[0].length) : rawFilename;
    const cleanFilename = buildCleanDownloadFilename(baseTitle, ext).replace(/["\r\n]/g, '');

    try {
      let current = parsedUrl;
      let upstream: Response | null = null;
      for (let hop = 0; hop <= 3; hop++) {
        if (!(await isAllowedDownloadUrl(current))) {
          res.status(403).json({ error: 'Disallowed download host' });
          return;
        }
        upstream = await fetch(current.toString(), {
          redirect: 'manual',
          headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36' },
        });
        if (upstream.status >= 300 && upstream.status < 400) {
          const location = upstream.headers.get('location');
          if (!location || hop === 3) break;
          current = new URL(location, current);
          continue;
        }
        break;
      }
      if (!upstream) {
        res.status(502).json({ error: 'Proxy download failed' });
        return;
      }
      if (!upstream.ok || !upstream.body) {
        res.status(upstream.status || 502).json({ error: 'Upstream download failed' });
        return;
      }

      const contentType =
        upstream.headers.get('content-type') ||
        (ext === 'mp3' ? 'audio/mpeg' : ext === 'm4a' ? 'audio/mp4' : 'video/mp4');
      res.setHeader('Content-Type', contentType);
      res.setHeader(
        'Content-Disposition',
        `attachment; filename="${cleanFilename}"; filename*=UTF-8''${encodeURIComponent(cleanFilename)}`
      );
      const contentLength = upstream.headers.get('content-length');
      if (contentLength) res.setHeader('Content-Length', contentLength);

      const readable = Readable.fromWeb(
        upstream.body as unknown as import('node:stream/web').ReadableStream
      );
      readable.on('error', () => {
        if (!res.headersSent) res.end();
      });
      req.on('close', () => {
        readable.destroy();
      });
      readable.pipe(res);
    } catch {
      if (!res.headersSent) {
        res.status(502).json({ error: 'Proxy download failed' });
      }
    }
  });

  if (process.env.NODE_ENV !== 'production') {
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  } else {
    const distDir = path.resolve(process.cwd(), 'dist');
    app.use(express.static(distDir));
    app.get('*', (_req, res) => {
      res.sendFile(path.join(distDir, 'index.html'));
    });
  }

  app.listen(PORT, '0.0.0.0', () => {
    console.log(`YTXTube Desktop server running at http://localhost:${PORT}`);
  });
}

startServer().catch((err) => {
  console.error('Failed to start YTXTube Desktop server:', err);
  process.exit(1);
});
