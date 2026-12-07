const http = require('http');
const dgram = require('dgram');
const os = require('os');
const path = require('path');
const { spawn } = require('child_process');
const { WebSocketServer } = require('ws');
const QRCode = require('qrcode');
const { fetchLyrics, cleanTrackMeta } = require('./lyrics-service');

const PORT = parseInt(process.env.PORT || '8765', 10);
const UDP_PORT = parseInt(process.env.UDP_PORT || '41234', 10);
const HOSTNAME = os.hostname();

function getLocalIPv4s() {
  const nets = os.networkInterfaces();
  const results = [];
  for (const name of Object.keys(nets)) {
    for (const net of nets[name] || []) {
      const familyV4 = net.family === 'IPv4' || net.family === 4;
      if (familyV4 && !net.internal) {
        results.push({ name, address: net.address, netmask: net.netmask });
      }
    }
  }
  // Prefer typical Wi-Fi / LAN 192.168.x.x or 10.x.x.x over virtual adapters
  results.sort((a, b) => {
    const score = (item) => {
      const n = item.name.toLowerCase();
      let s = 0;
      if (n.includes('wi-fi') || n.includes('wifi') || n.includes('wlan') || n.includes('ethernet')) s += 50;
      if (n.includes('vethernet') || n.includes('virtual') || n.includes('vmware') || n.includes('vbox') || n.includes('wsl') || n.includes('tailscale')) s -= 40;
      if (item.address.startsWith('192.168.')) s += 20;
      else if (item.address.startsWith('10.')) s += 10;
      return s;
    };
    return score(b) - score(a);
  });
  return results;
}

function getBroadcastAddresses(ips) {
  const broadcasts = new Set(['255.255.255.255']);
  for (const item of ips) {
    try {
      const ipParts = item.address.split('.').map(Number);
      const maskParts = item.netmask.split('.').map(Number);
      if (ipParts.length === 4 && maskParts.length === 4) {
        const bcast = ipParts.map((p, i) => (p | (~maskParts[i] & 255))).join('.');
        broadcasts.add(bcast);
      }
    } catch {}
  }
  return Array.from(broadcasts);
}

function createServerInstance(options = {}) {
  const port = options.port ?? PORT;
  const udpPort = options.udpPort ?? UDP_PORT;
  const enableSmtc = options.enableSmtc !== false;
  const enableUdp = options.enableUdp !== false;
  const quiet = Boolean(options.quiet);

  let currentState = {
    active: false,
    title: '',
    artist: '',
    album: '',
    sourceApp: '',
    playbackStatus: 'Stopped',
    positionMs: 0,
    durationMs: 0,
    serverTimestampMs: Date.now(),
  };

  let currentLyrics = {
    trackKey: '',
    status: 'idle',
    synced: false,
    lines: [],
    plainLines: [],
  };

  let lastTrackKey = '';
  let lastBroadcastJson = '';
  let lastBroadcastAt = 0;
  let smtcProcess = null;
  let stopping = false;
  let lyricsReqSeq = 0;

  const wsClients = new Set();

  function broadcast(payload) {
    const data = typeof payload === 'string' ? payload : JSON.stringify(payload);
    for (const ws of wsClients) {
      if (ws.readyState === 1) {
        try {
          ws.send(data);
        } catch {}
      }
    }
  }

  function makeTrackKey(state) {
    const meta = cleanTrackMeta(state.title, state.artist);
    return `${meta.artist.toLowerCase()}|${meta.title.toLowerCase()}`;
  }

  async function refreshLyricsForState(state, force = false) {
    const key = makeTrackKey(state);
    if (!state.active || !state.title) {
      currentLyrics = { trackKey: '', status: 'idle', synced: false, lines: [], plainLines: [] };
      broadcast({ type: 'lyrics', ...currentLyrics });
      return;
    }

    if (!force && key === currentLyrics.trackKey && currentLyrics.status !== 'idle') {
      return;
    }

    const reqId = ++lyricsReqSeq;
    currentLyrics = { trackKey: key, status: 'loading', synced: false, lines: [], plainLines: [] };
    broadcast({ type: 'lyrics', ...currentLyrics });

    const fetched = await fetchLyrics({
      title: state.title,
      artist: state.artist,
      album: state.album,
      durationMs: state.durationMs,
    });

    if (reqId !== lyricsReqSeq) return; // Stale response

    currentLyrics = {
      trackKey: key,
      ...fetched,
    };
    broadcast({ type: 'lyrics', ...currentLyrics });
  }

  function handleMediaStateUpdate(newState) {
    const prevKey = lastTrackKey;
    const prevStatus = currentState.playbackStatus;
    const prevPos = currentState.positionMs;

    currentState = {
      active: Boolean(newState.active),
      title: String(newState.title || ''),
      artist: String(newState.artist || ''),
      album: String(newState.album || ''),
      sourceApp: String(newState.sourceApp || ''),
      playbackStatus: String(newState.playbackStatus || 'Stopped'),
      positionMs: Number(newState.positionMs || 0),
      durationMs: Number(newState.durationMs || 0),
      serverTimestampMs: Number(newState.serverTimestampMs || Date.now()),
    };

    const nextKey = makeTrackKey(currentState);
    const trackChanged = nextKey !== prevKey;
    const statusChanged = currentState.playbackStatus !== prevStatus;
    const jumped = Math.abs(currentState.positionMs - prevPos) > 1500;
    const now = Date.now();

    if (trackChanged) {
      lastTrackKey = nextKey;
      refreshLyricsForState(currentState, false);
    }

    const packet = { type: 'state', ...currentState };
    const serialized = JSON.stringify(packet);

    if (trackChanged || statusChanged || jumped || now - lastBroadcastAt >= 1000 || serialized !== lastBroadcastJson && now - lastBroadcastAt >= 350) {
      lastBroadcastJson = serialized;
      lastBroadcastAt = now;
      broadcast(serialized);
    }
  }

  function sendSmtcCommand(cmdObj) {
    if (cmdObj.cmd === 'refresh') {
      refreshLyricsForState(currentState, true);
      broadcast({ type: 'state', ...currentState });
      return true;
    }
    if (!smtcProcess || !smtcProcess.stdin || smtcProcess.killed) {
      return false;
    }
    try {
      smtcProcess.stdin.write(JSON.stringify(cmdObj) + '\n', 'utf8');
      return true;
    } catch {
      return false;
    }
  }

  function startSmtcBridge() {
    if (!enableSmtc || stopping) return;
    const scriptPath = path.join(__dirname, 'smtc-bridge.ps1');
    smtcProcess = spawn(
      'powershell.exe',
      ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', scriptPath],
      { stdio: ['pipe', 'pipe', 'pipe'], windowsHide: true }
    );

    let buffer = '';
    smtcProcess.stdout.setEncoding('utf8');
    smtcProcess.stdout.on('data', (chunk) => {
      buffer += chunk;
      let idx;
      while ((idx = buffer.indexOf('\n')) !== -1) {
        const line = buffer.slice(0, idx).trim();
        buffer = buffer.slice(idx + 1);
        if (!line) continue;
        try {
          const msg = JSON.parse(line);
          if (msg.type === 'state') {
            handleMediaStateUpdate(msg);
          } else if (msg.type === 'ready' && !quiet) {
            console.log(`[SMTC] Windows medya köprüsü hazır (SMTC=${msg.smtcAvailable})`);
          }
        } catch {}
      }
    });

    smtcProcess.on('exit', () => {
      smtcProcess = null;
      if (!stopping) {
        setTimeout(startSmtcBridge, 2000);
      }
    });
  }

  async function renderDashboardHtml() {
    const ips = getLocalIPv4s();
    const primaryIp = ips[0]?.address || '127.0.0.1';
    const connectUri = `lyricscast://${primaryIp}:${port}`;
    const qrDataUrl = await QRCode.toDataURL(connectUri, {
      margin: 2,
      width: 240,
      color: { dark: '#FFFFFF', light: '#14151B' },
    });

    const ipListHtml = ips
      .map((i) => `<li><strong>${i.address}:${port}</strong> <span>(${i.name})</span></li>`)
      .join('');

    return `<!doctype html>
<html lang="tr">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>LyricsCast PC Sunucusu</title>
<style>
  body {
    margin: 0; min-height: 100vh; display: flex; align-items: center; justify-content: center;
    background: radial-gradient(circle at center, #42160B 0%, #140603 75%);
    color: #fff; font-family: 'Courier New', monospace; padding: 24px; box-sizing: border-box;
  }
  .card {
    background: #14151B; border: 1.5px solid #A83228; border-radius: 16px;
    padding: 28px; max-width: 480px; width: 100%; text-align: center;
    box-shadow: 0 12px 40px rgba(0,0,0,0.6);
  }
  h1 { margin: 0 0 8px; font-size: 22px; letter-spacing: 1px; color: #FFC82C; }
  .sub { color: #9A8F8D; font-size: 13px; margin-bottom: 20px; }
  .qr { background: #14151B; border: 2px solid #F44336; border-radius: 12px; padding: 10px; display: inline-block; }
  .qr img { display: block; width: 220px; height: 220px; }
  .uri { margin-top: 14px; font-size: 14px; color: #FFC82C; word-break: break-all; }
  ul { list-style: none; padding: 0; margin: 16px 0 0; text-align: left; }
  li { padding: 8px 12px; background: #1C1D25; border: 1px solid #3A2220; border-radius: 8px; margin-bottom: 8px; font-size: 13px; }
  li span { color: #9A8F8D; }
  .now { margin-top: 18px; padding-top: 14px; border-top: 1px solid #2D1D1B; font-size: 13px; color: #D8CFCB; }
</style>
</head>
<body>
  <div class="card">
    <h1>♪ LYRICSCAST PC</h1>
    <div class="sub">${HOSTNAME} — Aynı Wi-Fi'daki Android uygulamasından QR okutun veya IP girin</div>
    <div class="qr"><img src="${qrDataUrl}" alt="QR Code" /></div>
    <div class="uri">${connectUri}</div>
    <ul>${ipListHtml || '<li>Ağ adresi bulunamadı</li>'}</ul>
    <div class="now" id="now">Durum yükleniyor...</div>
  </div>
  <script>
    async function poll() {
      try {
        const r = await fetch('/api/state');
        const d = await r.json();
        const el = document.getElementById('now');
        if (d.state && d.state.active) {
          el.textContent = 'Çalan: ' + d.state.title + (d.state.artist ? ' — ' + d.state.artist : '') + ' [' + d.state.playbackStatus + ']';
        } else {
          el.textContent = 'Şu an bilgisayarda aktif bir şarkı algılanmadı.';
        }
      } catch {}
    }
    poll(); setInterval(poll, 2000);
  </script>
</body>
</html>`;
  }

  const httpServer = http.createServer(async (req, res) => {
    res.setHeader('Access-Control-Allow-Origin', '*');
    res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
    res.setHeader('Access-Control-Allow-Headers', 'Content-Type');
    if (req.method === 'OPTIONS') {
      res.writeHead(204);
      res.end();
      return;
    }

    const urlObj = new URL(req.url, `http://${req.headers.host || 'localhost'}`);
    const pathname = urlObj.pathname;

    if (req.method === 'GET' && pathname === '/') {
      const html = await renderDashboardHtml();
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end(html);
      return;
    }

    if (req.method === 'GET' && pathname === '/api/info') {
      const ips = getLocalIPv4s();
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(
        JSON.stringify({
          service: 'lyrics-cast',
          name: HOSTNAME,
          port,
          version: '1.0.0',
          ips: ips.map((i) => i.address),
          clients: wsClients.size,
        })
      );
      return;
    }

    if (req.method === 'GET' && pathname === '/api/state') {
      const ips = getLocalIPv4s();
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(
        JSON.stringify({
          state: currentState,
          lyrics: currentLyrics,
          clients: wsClients.size,
          port,
          hostname: HOSTNAME,
          primaryIp: ips[0]?.address || '127.0.0.1',
          ips: ips.map((i) => i.address),
        })
      );
      return;
    }

    if (req.method === 'GET' && pathname === '/api/qr.png') {
      const ips = getLocalIPv4s();
      const primaryIp = ips[0]?.address || '127.0.0.1';
      const connectUri = `lyricscast://${primaryIp}:${port}`;
      const pngBuf = await QRCode.toBuffer(connectUri, {
        type: 'png',
        margin: 2,
        width: 240,
        color: { dark: '#FFFFFF', light: '#14151B' },
      });
      res.writeHead(200, {
        'Content-Type': 'image/png',
        'Cache-Control': 'no-store',
      });
      res.end(pngBuf);
      return;
    }

    if (req.method === 'GET' && pathname === '/api/lyrics') {
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify(currentLyrics));
      return;
    }

    if (req.method === 'POST' && pathname.startsWith('/api/control/')) {
      const action = pathname.replace('/api/control/', '').trim();
      let body = '';
      req.on('data', (c) => (body += c));
      req.on('end', () => {
        let payload = {};
        try {
          if (body) payload = JSON.parse(body);
        } catch {}
        const ok = sendSmtcCommand({ cmd: action, ...payload });
        res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
        res.end(JSON.stringify({ ok, action }));
      });
      return;
    }

    res.writeHead(404, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify({ error: 'Not found' }));
  });

  const wss = new WebSocketServer({ server: httpServer, path: '/ws' });
  wss.on('connection', (ws) => {
    wsClients.add(ws);
    ws.send(JSON.stringify({ type: 'hello', name: HOSTNAME, version: '1.0.0' }));
    ws.send(JSON.stringify({ type: 'state', ...currentState }));
    ws.send(JSON.stringify({ type: 'lyrics', ...currentLyrics }));

    ws.on('message', (raw) => {
      try {
        const msg = JSON.parse(raw.toString('utf8'));
        if (msg && msg.cmd) {
          sendSmtcCommand(msg);
        } else if (msg && msg.type === 'ping') {
          ws.send(JSON.stringify({ type: 'pong', serverTimestampMs: Date.now() }));
        }
      } catch {}
    });

    ws.on('close', () => wsClients.delete(ws));
    ws.on('error', () => wsClients.delete(ws));
  });

  // UDP Auto-Discovery
  let udpSocket = null;
  let beaconTimer = null;

  function makeBeaconPayload() {
    const ips = getLocalIPv4s();
    return Buffer.from(
      JSON.stringify({
        service: 'lyrics-cast',
        name: HOSTNAME,
        ip: ips[0]?.address || '',
        ips: ips.map((i) => i.address),
        port,
        version: '1.0.0',
      }),
      'utf8'
    );
  }

  function startUdpDiscovery() {
    if (!enableUdp) return;
    udpSocket = dgram.createSocket({ type: 'udp4', reuseAddr: true });

    udpSocket.on('message', (msg, rinfo) => {
      const text = msg.toString('utf8').trim();
      if (text === 'LYRICSCAST_DISCOVER') {
        const payload = makeBeaconPayload();
        udpSocket.send(payload, 0, payload.length, rinfo.port, rinfo.address, () => {});
      }
    });

    udpSocket.on('error', () => {});

    udpSocket.bind(udpPort, () => {
      try {
        udpSocket.setBroadcast(true);
      } catch {}

      beaconTimer = setInterval(() => {
        if (!udpSocket) return;
        const ips = getLocalIPv4s();
        const payload = makeBeaconPayload();
        const bcasts = getBroadcastAddresses(ips);
        for (const addr of bcasts) {
          try {
            udpSocket.send(payload, 0, payload.length, udpPort, addr, () => {});
          } catch {}
        }
      }, 2000);
    });
  }

  async function start() {
    startSmtcBridge();
    startUdpDiscovery();

    await new Promise((resolve) => httpServer.listen(port, '0.0.0.0', resolve));

    if (!quiet) {
      const ips = getLocalIPv4s();
      const primaryIp = ips[0]?.address || '127.0.0.1';
      const connectUri = `lyricscast://${primaryIp}:${port}`;
      console.log('\n==================================================');
      console.log('  ♪  LYRICSCAST PC SUNUCUSU ÇALIŞIYOR');
      console.log('==================================================');
      console.log(`  Bilgisayar Adı : ${HOSTNAME}`);
      for (const item of ips) {
        console.log(`  Yerel Ağ IP    : ${item.address}:${port}  (${item.name})`);
      }
      console.log(`  Web / QR Panel : http://localhost:${port}`);
      console.log(`  UDP Keşif Port : ${udpPort}`);
      console.log('--------------------------------------------------');
      console.log('  Android uygulamasından bu QR kodu okutabilirsiniz:\n');
      try {
        const asciiQr = await QRCode.toString(connectUri, { type: 'terminal', small: true });
        console.log(asciiQr);
      } catch {}
      console.log('  Kapatmak için CTRL+C tuşlarına basın.\n');
    }

    return {
      port: httpServer.address().port,
      stop,
      injectState: handleMediaStateUpdate,
    };
  }

  async function stop() {
    stopping = true;
    if (beaconTimer) clearInterval(beaconTimer);
    if (udpSocket) {
      try {
        udpSocket.close();
      } catch {}
      udpSocket = null;
    }
    if (smtcProcess) {
      try {
        smtcProcess.stdin.write(JSON.stringify({ cmd: 'quit' }) + '\n');
      } catch {}
      try {
        smtcProcess.kill();
      } catch {}
      smtcProcess = null;
    }
    for (const ws of wsClients) {
      try {
        ws.close();
      } catch {}
    }
    wss.close();
    await new Promise((resolve) => httpServer.close(resolve));
  }

  return { start, stop, injectState: handleMediaStateUpdate };
}

if (require.main === module) {
  const srv = createServerInstance();
  srv.start();
  process.on('SIGINT', async () => {
    console.log('\nLyricsCast sunucusu kapatılıyor...');
    await srv.stop();
    process.exit(0);
  });
}

module.exports = { createServerInstance, getLocalIPv4s };
