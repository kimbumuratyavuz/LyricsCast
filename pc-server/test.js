const assert = require('assert');
const { spawn } = require('child_process');
const path = require('path');
const WebSocket = require('ws');
const { cleanTrackMeta, parseLrc, pickBestCandidate } = require('./lyrics-service');
const { createServerInstance } = require('./server');

async function runTests() {
  console.log('1. Testing cleanTrackMeta (Turkish & YouTube cleanup)...');
  {
    const a = cleanTrackMeta('Meltem Leylekoğlu - Sardunyalar (Official Music Video) [HD]', 'YouTube');
    assert.strictEqual(a.artist, 'Meltem Leylekoğlu');
    assert.strictEqual(a.title, 'Sardunyalar');

    const b = cleanTrackMeta('Kuzu Kuzu (Lyrics)', 'Tarkan - Topic');
    assert.strictEqual(b.artist, 'Tarkan');
    assert.strictEqual(b.title, 'Kuzu Kuzu');

    const c = cleanTrackMeta('Sardunyalar (feat. Konuk Sanatçı)', 'Meltem Leylekoğlu');
    assert.strictEqual(c.coreTitle, 'Sardunyalar');
  }

  console.log('2. Testing parseLrc (timestamps, multi-tags, Turkish UTF-8)...');
  {
    const sample = `
[ti:Sardunyalar]
[ar:Meltem Leylekoğlu]
[00:31.50]Ne olur ağlama kıyamam sana
[00:36.00][01:12.40]Bu aşk saklı içimde
[00:40.250]Sen de gitme acılarla
`;
    const lines = parseLrc(sample);
    assert.strictEqual(lines.length, 4);
    assert.strictEqual(lines[0].timeMs, 31500);
    assert.strictEqual(lines[0].text, 'Ne olur ağlama kıyamam sana');
    assert.strictEqual(lines[1].timeMs, 36000);
    assert.strictEqual(lines[1].text, 'Bu aşk saklı içimde');
    assert.strictEqual(lines[2].timeMs, 40250);
    assert.strictEqual(lines[3].timeMs, 72400);
    assert.strictEqual(lines[3].text, 'Bu aşk saklı içimde');
  }

  console.log('3. Testing pickBestCandidate...');
  {
    const best = pickBestCandidate(
      [
        { trackName: 'A', duration: 204, plainLyrics: 'plain only' },
        { trackName: 'B', duration: 205, syncedLyrics: '[00:01.00] hi' },
        { trackName: 'C', duration: 350, syncedLyrics: '[00:01.00] long version' },
      ],
      204
    );
    assert.strictEqual(best.trackName, 'B');
  }

  console.log('4. Testing smtc-bridge.ps1 protocol handshake...');
  await new Promise((resolve, reject) => {
    const ps = spawn(
      'powershell.exe',
      ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', path.join(__dirname, 'smtc-bridge.ps1')],
      { stdio: ['pipe', 'pipe', 'pipe'], windowsHide: true }
    );
    let gotReady = false;
    let gotState = false;
    const timer = setTimeout(() => {
      ps.kill();
      reject(new Error('SMTC bridge timed out'));
    }, 10000);

    let buf = '';
    ps.stdout.setEncoding('utf8');
    ps.stdout.on('data', (chunk) => {
      buf += chunk;
      let i;
      while ((i = buf.indexOf('\n')) !== -1) {
        const line = buf.slice(0, i).trim();
        buf = buf.slice(i + 1);
        if (!line) continue;
        const msg = JSON.parse(line);
        if (msg.type === 'ready') gotReady = true;
        if (msg.type === 'state') gotState = true;
        if (gotReady && gotState) {
          clearTimeout(timer);
          ps.stdin.write(JSON.stringify({ cmd: 'quit' }) + '\n');
          resolve();
        }
      }
    });
  });

  console.log('5. Testing HTTP + WebSocket live server...');
  const srv = createServerInstance({ port: 0, enableSmtc: false, enableUdp: false, quiet: true });
  const handle = await srv.start();
  try {
    const infoRes = await fetch(`http://127.0.0.1:${handle.port}/api/info`);
    assert.strictEqual(infoRes.status, 200);
    const info = await infoRes.json();
    assert.strictEqual(info.service, 'lyrics-cast');

    const dashRes = await fetch(`http://127.0.0.1:${handle.port}/`);
    assert.strictEqual(dashRes.status, 200);

    await new Promise((resolve, reject) => {
      const ws = new WebSocket(`ws://127.0.0.1:${handle.port}/ws`);
      let sawInjected = false;
      const t = setTimeout(() => reject(new Error('WS timeout')), 6000);

      ws.on('open', () => {
        handle.injectState({
          active: true,
          title: 'Sardunyalar',
          artist: 'Meltem Leylekoğlu',
          playbackStatus: 'Playing',
          positionMs: 36000,
          durationMs: 204000,
          serverTimestampMs: Date.now(),
        });
      });

      ws.on('message', (raw) => {
        const msg = JSON.parse(raw.toString('utf8'));
        if (msg.type === 'state' && msg.title === 'Sardunyalar') {
          sawInjected = true;
          clearTimeout(t);
          ws.close();
          resolve();
        }
      });

      ws.on('error', (e) => {
        clearTimeout(t);
        reject(e);
      });
    });
  } finally {
    await handle.stop();
  }

  console.log('ALL PC SERVER TESTS PASSED!');
}

runTests().catch((err) => {
  console.error('TEST FAILED:', err);
  process.exit(1);
});
