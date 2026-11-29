import http from 'node:http';
import { readFile } from 'node:fs/promises';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = dirname(fileURLToPath(import.meta.url));
const port = Number(process.env.AURA_FRONTEND_PORT || 5173);
const backendPort = Number(process.env.AURA_BACKEND_PORT || process.env.SERVER_PORT || 8080);
const files = new Map([
  ['/', 'index.html'], ['/index.html', 'index.html'], ['/app.js', 'app.js'],
  ['/knowledge.js', 'knowledge.js'], ['/applications.js', 'applications.js'], ['/app.css', 'app.css'], ['/demo.html', 'demo.html'], ['/demo.js', 'demo.js'],
  ['/demo.css', 'demo.css']
]);
const types = { html: 'text/html; charset=utf-8', css: 'text/css; charset=utf-8', js: 'text/javascript; charset=utf-8' };
const hosts = new Set(['localhost', '127.0.0.1']);
function localHost(value) {
  try { return hosts.has(new URL(value).hostname); } catch { return false; }
}

http.createServer(async (request, response) => {
  if (!localHost('http://' + (request.headers.host || ''))) {
    response.writeHead(403).end();
    return;
  }
  let url;
  try { url = new URL(request.url, 'http://127.0.0.1'); }
  catch { response.writeHead(400).end(); return; }
  if (url.pathname.startsWith('/api/')) {
    if (request.headers.origin && new URL('http://' + request.headers.host).origin !== request.headers.origin) {
      response.writeHead(403).end();
      return;
    }
    // A browser on a different site must never start or change local jobs.
    if (request.headers['sec-fetch-site'] === 'cross-site') {
      response.writeHead(403).end();
      return;
    }
    const upstream = http.request({
      hostname: '127.0.0.1', port: backendPort, path: url.pathname + url.search,
      method: request.method, headers: { ...request.headers, host: '127.0.0.1:' + backendPort }
    }, (incoming) => {
      response.writeHead(incoming.statusCode || 502, incoming.headers);
      incoming.pipe(response);
    });
    upstream.on('error', () => {
      if (response.headersSent) response.destroy();
      else response.writeHead(502, { 'Content-Type': 'application/json' }).end(JSON.stringify({ message: 'The local VyuhaTrace backend could not be reached.' }));
    });
    request.on('aborted', () => upstream.destroy());
    request.pipe(upstream);
    return;
  }
  const fixture = /^\/training\/([a-z][a-z0-9-]*\.(?:html|css|js))$/.exec(url.pathname);
  const name = files.get(url.pathname) || (fixture ? 'training/' + fixture[1] : null);
  if (!name || !['GET', 'HEAD'].includes(request.method)) {
    response.writeHead(404).end();
    return;
  }
  try {
    const bytes = await readFile(join(root, name));
    response.writeHead(200, {
      'Content-Type': types[name.split('.').pop()], 'Cache-Control': 'no-store',
      'X-Content-Type-Options': 'nosniff', 'X-Frame-Options': 'DENY',
      'Content-Security-Policy': "default-src 'self'; connect-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'"
    });
    response.end(request.method === 'HEAD' ? undefined : bytes);
  } catch (err) { response.writeHead(err.code === 'ENOENT' ? 404 : 500).end('Asset could not be read.'); }
}).listen(port, '127.0.0.1', () => {
  process.stdout.write('VyuhaTrace workspace listening at http://127.0.0.1:' + port + '\n');
});
