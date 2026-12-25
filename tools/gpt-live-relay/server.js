'use strict';
const http = require('node:http');
const { createHash, timingSafeEqual } = require('node:crypto');
const { WebSocket, WebSocketServer } = require('ws');
const MODEL = 'gpt-live-1.2';
const UPSTREAM = 'wss://api.openai.com/v1/live/sessions';
const PATH = '/v1/live/sessions';
const MAX_JSON = 100_000;
const START_TIMEOUT = 20_000;
const CLOSE_TIMEOUT = 10_000;
const hash = value => createHash('sha256').update(value).digest();
function verify(req, secret) {
  const header = req.headers.authorization;
  if (typeof header !== 'string' || !header.startsWith('Bearer ') || header.length > 600) return false;
  return timingSafeEqual(hash(header.slice(7)), hash(secret));
}
function safeParse(data, binary) {
  if (binary || data.length > MAX_JSON) throw Error('invalid event');
  const value = JSON.parse(data.toString('utf8'));
  if (!value || typeof value !== 'object' || Array.isArray(value) || typeof value.type !== 'string') throw Error('invalid event');
  return value;
}
function normalizeStart(event) {
  if (event.type !== 'session.start' || !event.session || event.session.model !== MODEL) throw Error('model not authorized');
  // Relay owns all costly settings. Don't forward caller-supplied instructions/tools/history.
  return {
    type: 'session.start',
    session: {
      model: MODEL,
      instructions: '自然简短地进行语音对话。只使用本次通话内容；本次没有后台工具，避免发起委托。',
      audio: { format: { type: 'audio/pcm', rate: 24000 }, output: { voice: 'marin' } },
      delegation: { type: 'client' },
    },
  };
}
function normalizeCommand(event, knownDelegations) {
  switch (event.type) {
    case 'session.input_audio.append': {
      const raw = event.audio;
      if (typeof raw !== 'string' || raw.length > 2560 || !/^[A-Za-z0-9+/]+={0,2}$/.test(raw)) throw Error('invalid PCM');
      const bytes = Buffer.from(raw, 'base64');
      if (!bytes.length || bytes.length % 2 || bytes.length > 1920 || bytes.toString('base64') !== raw) throw Error('invalid PCM');
      return { type: event.type, audio: raw };
    }
    case 'session.input_audio.mute':
    case 'session.input_audio.unmute':
    case 'session.close':
      return { type: event.type };
    case 'session.commentary.append':
      if (typeof event.delegation_id !== 'string' || !knownDelegations.delete(event.delegation_id)) throw Error('unknown delegation');
      return { type: event.type, delegation_id: event.delegation_id, content: 'No backend tools are connected for this voice-only call. Tell the caller that limitation.' };
    default: throw Error('unsupported client event');
  }
}
function createRelay({ apiKey, relayToken, maxDurationMs = 600_000, maxSessions = 1, upstreamFactory }) {
  if (!apiKey || typeof relayToken !== 'string' || relayToken.length < 24 || relayToken.length > 512 ||
      !/^[!-~]+$/.test(relayToken) || relayToken === apiKey || relayToken.startsWith('sk-')) {
    throw Error('Configure OPENAI_API_KEY and a separate LIVE_RELAY_TOKEN (at least 24 printable characters)');
  }
  if (!Number.isSafeInteger(maxSessions) || maxSessions < 1 || maxSessions > 4 ||
      !Number.isSafeInteger(maxDurationMs) || maxDurationMs < 30_000 || maxDurationMs > 30 * 60_000) {
    throw Error('Invalid relay limits');
  }
  const server = http.createServer((req, res) => { res.writeHead(404); res.end(); });
  const wss = new WebSocketServer({ noServer: true, maxPayload: MAX_JSON, perMessageDeflate: false });
  let slots = 0;
  server.on('upgrade', (req, socket, head) => {
    const reject = code => { socket.write('HTTP/1.1 ' + code + '\r\nConnection: close\r\n\r\n'); socket.destroy(); };
    if (req.url !== PATH) return reject('404 Not Found');
    if (req.method !== 'GET' || req.headers.upgrade?.toLowerCase() !== 'websocket' ||
        req.headers['sec-websocket-version'] !== '13' ||
        !/^[A-Za-z0-9+/]{22}==$/.test(req.headers['sec-websocket-key'] || '')) return reject('400 Bad Request');
    if (!verify(req, relayToken)) return reject('401 Unauthorized');
    if (slots >= maxSessions) return reject('429 Too Many Requests');
    slots++;
    try {
      wss.handleUpgrade(req, socket, head, client => wss.emit('connection', client));
    } catch (_) { slots--; socket.destroy(); }
  });
  wss.on('connection', client => {
    let upstream = null, ready = false, opening = false, closing = false, finalized = false, released = false;
    let closeTimer = null, duration = null, heartbeat = null, startTimer = null;
    let lastSeen = true;
    let availableAudioBytes = 48_000, lastBudgetAt = Date.now();
    const delegates = new Set();
    function release() {
      if (released) return;
      released = true;
      clearTimeout(startTimer); clearTimeout(closeTimer); clearTimeout(duration); clearInterval(heartbeat);
      slots--;
      if (upstream && upstream.readyState !== WebSocket.CLOSED) upstream.terminate();
      if (client.readyState !== WebSocket.CLOSED) client.terminate();
    }
    function beginClose() {
      if (closing) return;
      closing = true;
      clearTimeout(startTimer); clearTimeout(duration);
      if (upstream && upstream.readyState === WebSocket.OPEN) {
        upstream.send(JSON.stringify({ type: 'session.close' }), err => { if (err) release(); });
        closeTimer = setTimeout(release, CLOSE_TIMEOUT);
      } else release();
    }
    function rejectCall() {
      if (client.readyState === WebSocket.OPEN) {
        client.send(JSON.stringify({ type: 'error', code: 'relay_error' }), () => { if (client.readyState === WebSocket.OPEN) client.close(1008); });
      }
      beginClose();
    }
    // Bound both authenticated idle sockets and upstream startup.
    startTimer = setTimeout(rejectCall, START_TIMEOUT);
    duration = setTimeout(beginClose, maxDurationMs);
    client.on('pong', () => { lastSeen = true; });
    heartbeat = setInterval(() => {
      if (!lastSeen) { client.terminate(); beginClose(); return; }
      lastSeen = false;
      if (client.readyState === WebSocket.OPEN) client.ping();
    }, 15_000);
    client.on('error', beginClose);
    client.on('close', beginClose);
    client.on('message', (data, binary) => {
      if (closing) return;
      try {
        const raw = safeParse(data, binary);
        if (!opening) {
          const start = normalizeStart(raw);
          opening = true;
          upstream = upstreamFactory ? upstreamFactory() : new WebSocket(UPSTREAM, {
            headers: { Authorization: 'Bearer ' + apiKey }, handshakeTimeout: 15_000,
            followRedirects: false, perMessageDeflate: false, maxPayload: MAX_JSON,
          });
          upstream.on('open', () => {
            if (closing) { upstream.terminate(); release(); return; }
            upstream.send(JSON.stringify(start), err => { if (err) rejectCall(); });
          });
          upstream.on('message', (chunk, isBinary) => {
            try {
              const event = safeParse(chunk, isBinary);
              if (event.type === 'session.started') {
                if (ready || !event.session || event.session.model !== MODEL ||
                    event.session.delegation?.type !== 'client' || event.session.audio?.format?.type !== 'audio/pcm' ||
                    event.session.audio?.format?.rate !== 24000 || event.session.audio?.output?.voice !== 'marin') throw Error('bad startup');
                ready = true;
                clearTimeout(startTimer);
              }
              if (event.type === 'session.delegation.created') {
                if (!event.delegation || event.delegation.target !== 'client' || typeof event.delegation.id !== 'string' ||
                    event.delegation.id.length > 512 || delegates.size >= 4) throw Error('bad delegation');
                delegates.add(event.delegation.id);
              }
              if (event.type === 'response.event' || event.type === 'decision.event') throw Error('unexpected backend billing');
              // Disconnect if the client stalls; avoid buffering seconds of conversation.
              if (client.readyState === WebSocket.OPEN) {
                if (client.bufferedAmount > 100_000) throw Error('slow client');
                // The upstream error may include sensitive request content. Redact it.
                const safe = event.type === 'error' ? JSON.stringify({ type: 'error', code: 'upstream_error' }) : chunk.toString();
                if (!closing || event.type === 'session.closed' || event.type === 'error') {
                  client.send(safe, err => { if (err) beginClose(); });
                }
              }
              if (event.type === 'session.closed') {
                finalized = true; closing = true; clearTimeout(closeTimer);
                // ws close follows queued terminal event.
                if (client.readyState === WebSocket.OPEN) client.close(1000);
                if (upstream.readyState === WebSocket.OPEN) upstream.close(1000);
                closeTimer = setTimeout(release, 1000);
              } else if (event.type === 'error') beginClose();
            } catch (_) { rejectCall(); }
          });
          upstream.on('error', rejectCall);
          upstream.on('close', () => {
            if (!finalized && client.readyState === WebSocket.OPEN) {
              client.send(JSON.stringify({ type: 'error', code: 'upstream_disconnected' }), () => release());
              setTimeout(release, 500);
            } else if (finalized) {
              if (client.readyState === WebSocket.OPEN) client.close(1000);
              // Do not truncate the terminal event already queued to the client.
              if (!closeTimer) closeTimer = setTimeout(release, 1000);
            } else release();
          });
          return;
        }
        if (!ready) throw Error('input before session.started');
        const command = normalizeCommand(raw, delegates);
        if (command.type === 'session.close') return beginClose();
        if (command.type === 'session.input_audio.append') {
          const now = Date.now();
          availableAudioBytes = Math.min(48_000, availableAudioBytes + Math.max(0, now - lastBudgetAt) * 48);
          lastBudgetAt = now;
          availableAudioBytes -= Buffer.from(command.audio, 'base64').length;
          if (availableAudioBytes < 0) throw Error('input audio above realtime rate');
        }
        if (upstream.readyState !== WebSocket.OPEN || upstream.bufferedAmount > 96_000) throw Error('upstream congested');
        upstream.send(JSON.stringify(command), err => { if (err) rejectCall(); });
      } catch (_) { rejectCall(); }
    });
  });
  return server;
}
module.exports = { createRelay, normalizeStart, normalizeCommand, verify };
if (require.main === module) {
  // Loopback only. Put an authenticated TLS reverse proxy in front; never expose plain WS externally.
  const port = Number(process.env.LIVE_RELAY_PORT || 8787);
  if (!Number.isInteger(port) || port < 1024 || port > 65535) throw Error('Invalid port');
  const server = createRelay({
    apiKey: process.env.OPENAI_API_KEY,
    relayToken: process.env.LIVE_RELAY_TOKEN,
    maxDurationMs: Number(process.env.LIVE_RELAY_MAX_SECONDS || 600) * 1000,
    maxSessions: Number(process.env.LIVE_RELAY_MAX_SESSIONS || 1),
  });
  server.listen(port, '127.0.0.1', () => console.log('GPT-Live relay listening on loopback only'));
}
