const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

const CACHE_DIR = path.join(__dirname, 'cache');
const memoryCache = new Map();

function ensureCacheDir() {
  if (!fs.existsSync(CACHE_DIR)) {
    fs.mkdirSync(CACHE_DIR, { recursive: true });
  }
}

function cleanTrackMeta(rawTitle = '', rawArtist = '') {
  let title = String(rawTitle || '').trim();
  let artist = String(rawArtist || '').trim();

  // Remove generic browser/app names mistakenly placed in artist
  const genericArtists = /^(youtube(\s+music)?|google\s+chrome|microsoft\s+edge|brave|firefox|opera|vlc|unknown(\s+artist)?|spotify)$/i;
  if (genericArtists.test(artist)) {
    artist = '';
  }

  // Strip " - Topic", "VEVO", "Official" from artist
  artist = artist
    .replace(/\s*-\s*Topic$/i, '')
    .replace(/VEVO$/i, '')
    .replace(/\s+Official$/i, '')
    .trim();

  // Strip common YouTube / streaming suffixes from title
  const stripPatterns = [
    /\s*[\(\[](?:official\s*(?:music\s*)?(?:video|audio|lyric(?:s)?\s*video|visualizer|hd|4k|clip)|lyric(?:s)?\s*(?:video)?|audio\s*only|music\s*video|hd|hq|4k|remastered(?:\s*\d{4})?|explicit|clean|live(?:\s+at[^\)\]]*)?|full\s*audio|klip|resmi\s*klip|sözleri|şarkı\s*sözleri)[\)\]]/gi,
    /\s*[\|\•]\s*.*$/g,
    /\s*#\w+/g,
  ];

  for (const re of stripPatterns) {
    title = title.replace(re, '');
  }
  title = title.replace(/\s{2,}/g, ' ').trim();

  // If artist is empty and title has "Artist - Track", split it
  if (!artist) {
    const splitMatch = title.match(/^(.+?)\s+[-–—]\s+(.+)$/);
    if (splitMatch) {
      artist = splitMatch[1].trim();
      title = splitMatch[2].trim();
    }
  } else {
    // If title redundantly starts with "Artist - ", strip prefix
    const escapedArtist = artist.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    const prefixRe = new RegExp(`^${escapedArtist}\\s*[-–—:]\\s*`, 'i');
    title = title.replace(prefixRe, '').trim();
  }

  // Also strip trailing "(feat. ...)" / "ft. ..." into a fallback variant when searching
  const coreTitle = title
    .replace(/\s*[\(\[](?:feat\.?|ft\.?|featuring)\s+[^\)\]]+[\)\]]/gi, '')
    .replace(/\s+(?:feat\.?|ft\.?|featuring)\s+.+$/gi, '')
    .trim();

  return {
    title,
    coreTitle: coreTitle || title,
    artist,
  };
}

function parseLrc(lrcText) {
  if (!lrcText || typeof lrcText !== 'string') {
    return [];
  }

  let globalOffsetMs = 0;
  const offsetMatch = lrcText.match(/\[offset:\s*([+-]?\d+)\s*\]/i);
  if (offsetMatch) {
    globalOffsetMs = parseInt(offsetMatch[1], 10) || 0;
  }

  const lines = [];
  const rawLines = lrcText.split(/\r?\n/);
  const timeTagRe = /\[(\d{1,3}):(\d{2})(?:[\.:](\d{1,3}))?\]/g;

  for (const rawLine of rawLines) {
    const trimmed = rawLine.trim();
    if (!trimmed) continue;

    timeTagRe.lastIndex = 0;
    const timestamps = [];
    let match;
    while ((match = timeTagRe.exec(trimmed)) !== null) {
      const minutes = parseInt(match[1], 10);
      const seconds = parseInt(match[2], 10);
      const fracStr = match[3] || '0';
      let millis = 0;
      if (fracStr.length === 1) millis = parseInt(fracStr, 10) * 100;
      else if (fracStr.length === 2) millis = parseInt(fracStr, 10) * 10;
      else millis = parseInt(fracStr.slice(0, 3), 10);

      const totalMs = Math.max(0, minutes * 60000 + seconds * 1000 + millis - globalOffsetMs);
      timestamps.push(totalMs);
    }

    if (timestamps.length === 0) continue;

    const text = trimmed.replace(timeTagRe, '').trim();
    for (const timeMs of timestamps) {
      lines.push({ timeMs, text });
    }
  }

  lines.sort((a, b) => a.timeMs - b.timeMs);

  // Drop leading empty lines, keep non-empty lines (or musical pause markers)
  const cleaned = [];
  for (const item of lines) {
    if (!item.text) {
      if (cleaned.length > 0 && cleaned[cleaned.length - 1].text !== '♪') {
        cleaned.push({ timeMs: item.timeMs, text: '♪' });
      }
    } else {
      cleaned.push(item);
    }
  }
  while (cleaned.length > 0 && cleaned[cleaned.length - 1].text === '♪') {
    cleaned.pop();
  }

  return cleaned;
}

function parsePlainLyrics(plainText) {
  if (!plainText || typeof plainText !== 'string') return [];
  return plainText
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter((l) => l.length > 0);
}

function pickBestCandidate(candidates, targetDurationSec) {
  if (!Array.isArray(candidates) || candidates.length === 0) return null;

  const valid = candidates.filter((c) => c && (c.syncedLyrics || c.plainLyrics));
  if (valid.length === 0) return null;

  const scored = valid.map((c) => {
    let score = 0;
    if (c.syncedLyrics && c.syncedLyrics.trim().length > 0) score += 100;
    else if (c.plainLyrics && c.plainLyrics.trim().length > 0) score += 20;

    if (targetDurationSec > 0 && typeof c.duration === 'number' && c.duration > 0) {
      const diff = Math.abs(c.duration - targetDurationSec);
      if (diff <= 3) score += 40;
      else if (diff <= 8) score += 25;
      else if (diff <= 20) score += 10;
      else score -= Math.min(30, diff / 4);
    }
    return { c, score };
  });

  scored.sort((a, b) => b.score - a.score);
  return scored[0].c;
}

async function fetchJson(url, timeoutMs = 8000) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      signal: controller.signal,
      headers: {
        'User-Agent': 'LyricsCast/1.0.0 (Windows LAN Companion)',
        Accept: 'application/json',
      },
    });
    if (!res.ok) return null;
    return await res.json();
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

function formatResult(record, cleanedMeta) {
  if (!record) {
    return {
      status: 'not_found',
      synced: false,
      lines: [],
      plainLines: [],
      matchedTitle: cleanedMeta.title,
      matchedArtist: cleanedMeta.artist,
      source: 'lrclib',
    };
  }

  const parsedSynced = parseLrc(record.syncedLyrics);
  if (parsedSynced.length > 0) {
    return {
      status: 'found',
      synced: true,
      lines: parsedSynced,
      plainLines: parsePlainLyrics(record.plainLyrics),
      matchedTitle: record.trackName || cleanedMeta.title,
      matchedArtist: record.artistName || cleanedMeta.artist,
      source: 'lrclib',
    };
  }

  const plainLines = parsePlainLyrics(record.plainLyrics);
  if (plainLines.length > 0) {
    return {
      status: 'found',
      synced: false,
      lines: [],
      plainLines,
      matchedTitle: record.trackName || cleanedMeta.title,
      matchedArtist: record.artistName || cleanedMeta.artist,
      source: 'lrclib',
    };
  }

  return {
    status: 'not_found',
    synced: false,
    lines: [],
    plainLines: [],
    matchedTitle: cleanedMeta.title,
    matchedArtist: cleanedMeta.artist,
    source: 'lrclib',
  };
}

async function fetchLyrics({ title, artist, album = '', durationMs = 0 }) {
  const meta = cleanTrackMeta(title, artist);
  if (!meta.title) {
    return formatResult(null, meta);
  }

  const cacheKey = `${meta.artist.toLowerCase()}|${meta.title.toLowerCase()}`;
  if (memoryCache.has(cacheKey)) {
    return memoryCache.get(cacheKey);
  }

  const hash = crypto.createHash('sha1').update(cacheKey).digest('hex');
  const cacheFile = path.join(CACHE_DIR, `${hash}.json`);
  try {
    if (fs.existsSync(cacheFile)) {
      const cached = JSON.parse(fs.readFileSync(cacheFile, 'utf8'));
      if (cached && cached.status === 'found') {
        memoryCache.set(cacheKey, cached);
        return cached;
      }
    }
  } catch {}

  const durationSec = durationMs > 0 ? Math.round(durationMs / 1000) : 0;
  let record = null;

  // Strategy 1: Exact /api/get when both title & artist exist
  if (meta.artist && meta.title) {
    const params = new URLSearchParams({
      track_name: meta.title,
      artist_name: meta.artist,
    });
    if (album) params.set('album_name', album);
    if (durationSec > 0) params.set('duration', String(durationSec));

    const exact = await fetchJson(`https://lrclib.net/api/get?${params.toString()}`);
    if (exact && (exact.syncedLyrics || exact.plainLyrics)) {
      record = exact;
    }
  }

  // Strategy 2: Structured search (track_name + artist_name)
  if (!record || !record.syncedLyrics) {
    const params = new URLSearchParams({ track_name: meta.coreTitle });
    if (meta.artist) params.set('artist_name', meta.artist);
    const list = await fetchJson(`https://lrclib.net/api/search?${params.toString()}`);
    const best = pickBestCandidate(list, durationSec);
    if (best && (!record || best.syncedLyrics)) {
      record = best;
    }
  }

  // Strategy 3: Broad query search
  if (!record || !record.syncedLyrics) {
    const query = [meta.artist, meta.coreTitle].filter(Boolean).join(' ');
    const params = new URLSearchParams({ q: query });
    const list = await fetchJson(`https://lrclib.net/api/search?${params.toString()}`);
    const best = pickBestCandidate(list, durationSec);
    if (best && (!record || best.syncedLyrics)) {
      record = best;
    }
  }

  const result = formatResult(record, meta);
  memoryCache.set(cacheKey, result);

  if (result.status === 'found') {
    try {
      ensureCacheDir();
      fs.writeFileSync(cacheFile, JSON.stringify(result), 'utf8');
    } catch {}
  }

  return result;
}

module.exports = {
  cleanTrackMeta,
  parseLrc,
  parsePlainLyrics,
  pickBestCandidate,
  fetchLyrics,
};
