import crypto from 'node:crypto';
import type { AccountProfile } from '../src/types.ts';

export interface YouTubeAuthSession {
  cookieHeader: string;
  sapisid: string;
  profile: AccountProfile;
}

export function extractSapisidFromCookie(cookieHeader: string): string | null {
  const parts = cookieHeader.split(';');
  const map = new Map<string, string>();
  for (const part of parts) {
    const eq = part.indexOf('=');
    if (eq <= 0) continue;
    const key = part.slice(0, eq).trim();
    const val = part.slice(eq + 1).trim();
    if (key && val) map.set(key, val);
  }
  return map.get('SAPISID') || map.get('__Secure-3PAPISID') || map.get('__Secure-1PAPISID') || null;
}

export function buildSapisidAuthHeader(sapisid: string, origin = 'https://www.youtube.com'): string {
  const ts = Math.floor(Date.now() / 1000);
  const hash = crypto.createHash('sha1').update(`${ts} ${sapisid} ${origin}`).digest('hex');
  return `SAPISIDHASH ${ts}_${hash} SAPISID1PHASH ${ts}_${hash} SAPISID3PHASH ${ts}_${hash}`;
}

export function buildYouTubeAuthHeaders(session?: YouTubeAuthSession | null): Record<string, string> {
  if (!session?.cookieHeader || !session?.sapisid) return {};
  return {
    Cookie: session.cookieHeader,
    Authorization: buildSapisidAuthHeader(session.sapisid),
    Origin: 'https://www.youtube.com',
    Referer: 'https://www.youtube.com/',
    'X-Origin': 'https://www.youtube.com',
    'X-Youtube-Bootstrap-Logged-In': 'true',
  };
}
