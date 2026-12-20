// Minimal Gemini proxy. No dependencies. Node 18+.
// GEMINI_API_KEY=... APP_TOKEN=... node server.js
const http = require('http');
const crypto = require('crypto');

const { GEMINI_API_KEY, APP_TOKEN } = process.env;
const UPSTREAM = process.env.UPSTREAM || 'https://generativelanguage.googleapis.com';
const PORT = Number(process.env.PORT || 8787);
const HOST = process.env.HOST || '127.0.0.1';
const LIMIT = 20 * 1024 * 1024;

if (!GEMINI_API_KEY || !APP_TOKEN || APP_TOKEN.length < 24) {
  console.error('Set GEMINI_API_KEY and APP_TOKEN (at least 24 characters).');
  process.exit(1);
}

const hash = s => crypto.createHash('sha256').update(s).digest();
const expected = hash(`Bearer ${APP_TOKEN}`);
let hits = 0;
setInterval(() => { hits = 0; }, 60_000).unref();

function send(res, code, body) {
  res.writeHead(code, { 'Content-Type': 'application/json' });
  res.end(typeof body === 'string' ? body : JSON.stringify(body));
}
const fail = (res, code, message) => send(res, code, { error: { message } });

http.createServer((req, res) => {
  if (++hits > 120) return fail(res, 429, 'Rate limit reached');
  if (!crypto.timingSafeEqual(hash(req.headers.authorization || ''), expected)) return fail(res, 401, 'Bad token');

  const url = new URL(req.url, 'http://local');
  const list = req.method === 'GET' && url.pathname === '/v1beta/models';
  const generate = req.method === 'POST' && /^\/v1beta\/models\/[A-Za-z0-9._-]+:generateContent$/.test(url.pathname);
  if (!list && !generate) return fail(res, 404, 'Not found');

  const chunks = [];
  let size = 0;
  req.on('data', c => {
    size += c.length;
    if (size > LIMIT) { fail(res, 413, 'Request too large'); req.destroy(); } else chunks.push(c);
  });
  req.on('end', async () => {
    if (res.writableEnded) return;
    try {
      const upstream = await fetch(UPSTREAM + url.pathname + url.search, {
        method: req.method,
        headers: { 'x-goog-api-key': GEMINI_API_KEY, 'Content-Type': 'application/json' },
        body: generate ? Buffer.concat(chunks) : undefined,
        signal: AbortSignal.timeout(120_000),
      });
      send(res, upstream.status, await upstream.text());
    } catch (e) {
      console.error(e.message);
      fail(res, 502, 'Could not reach Gemini');
    }
  });
}).listen(PORT, HOST, () => console.log(`ELSA backend on http://${HOST}:${PORT}`));
