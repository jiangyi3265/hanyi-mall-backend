// Serve the built H5 and admin applications against the isolated local backend.
import http from 'node:http';
import net from 'node:net';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const previousRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../runtime/local-deploy/web');
const h5Root = path.resolve(process.env.LOCAL_H5_ROOT || previousRoot);
const adminRoot = path.resolve(process.env.LOCAL_ADMIN_ROOT || path.join(previousRoot, 'admin'));
const port = 5188;
const apiPort = 38081;
const mime = {'.html':'text/html; charset=utf-8','.js':'text/javascript; charset=utf-8','.css':'text/css; charset=utf-8','.json':'application/json','.svg':'image/svg+xml','.png':'image/png','.jpg':'image/jpeg','.jpeg':'image/jpeg','.webp':'image/webp','.gif':'image/gif','.ico':'image/x-icon','.woff':'font/woff','.woff2':'font/woff2','.ttf':'font/ttf','.mp4':'video/mp4','.mp3':'audio/mpeg','.wasm':'application/wasm'};
function apiPath(url) { return url.replace(/^\/(?:prod-api|dev-api)(?=\/|\?|$)/, '') || '/'; }
function isApi(url) { return /^\/(?:app|profile|prod-api|dev-api)(?:\/|\?|$)/.test(url); }
const server = http.createServer((req, res) => {
  const requestUrl = new URL(req.url, 'http://localhost');
  if (requestUrl.pathname === '/payment-return.html') {
    const id = requestUrl.searchParams.get('orderId');
    res.writeHead(302, {Location:'/?sqb_return='+(/^[1-9][0-9]{0,17}$/.test(id || '') ? id : 'orders'),'Cache-Control':'no-store'});
    return res.end();
  }
  if (requestUrl.pathname === '/payment-return-trace') {res.writeHead(204,{'Cache-Control':'no-store'});return res.end();}
  if (requestUrl.pathname === '/payment-checkout.html') {
    res.writeHead(503,{'Content-Type':'text/plain; charset=utf-8','Cache-Control':'no-store'});
    return res.end('本地环境未启用真实支付。');
  }
  if (req.url === '/__local_health') {
    res.writeHead(200, {'Content-Type':'application/json'});
    return res.end(JSON.stringify({service:'hanyi-local',backendPort:apiPort}));
  }
  if (isApi(req.url)) {
    const forward = http.request({hostname:'127.0.0.1',port:apiPort,path:apiPath(req.url),method:req.method,
      headers:{...req.headers,'x-forwarded-proto':'http','x-forwarded-host':req.headers.host}}, response => {
      res.writeHead(response.statusCode, response.headers); response.pipe(res);
    });
    forward.on('error', () => {if (!res.headersSent) res.writeHead(502, {'Content-Type':'application/json'}); res.end('{"code":502,"msg":"Local backend unavailable"}');});
    req.on('aborted', () => forward.destroy());
    return req.pipe(forward);
  }
  if (!['GET','HEAD'].includes(req.method)) {res.writeHead(405);return res.end();}
  let pathname;
  try {pathname = decodeURIComponent(new URL(req.url, 'http://localhost').pathname);} catch {res.writeHead(400);return res.end();}
  if (pathname === '/admin') {res.writeHead(302,{Location:'/admin/'});return res.end();}
  const isAdmin = pathname.startsWith('/admin/');
  const root = isAdmin ? adminRoot : h5Root;
  if (isAdmin) pathname = pathname.slice('/admin'.length);
  let filename = path.resolve(root, '.' + pathname);
  if (!filename.startsWith(root + path.sep) && filename !== root) {res.writeHead(403);return res.end();}
  try {
    if (fs.statSync(filename).isDirectory()) filename = path.join(filename, 'index.html');
  } catch {
    if (path.extname(pathname)) {res.writeHead(404);return res.end();}
    filename = path.join(root, 'index.html');
  }
  try {
    const stat = fs.statSync(filename);
    if (!stat.isFile()) {res.writeHead(404);return res.end();}
    const headers = {'Content-Type':mime[path.extname(filename)] || 'application/octet-stream','Cache-Control':'no-cache','X-Content-Type-Options':'nosniff','Content-Length':stat.size};
    let start = 0, end = stat.size - 1;
    if (req.headers.range) {
      const match = /^bytes=(\d+)-(\d*)$/.exec(req.headers.range);
      if (!match) {res.writeHead(416);return res.end();}
      start = Number(match[1]); end = match[2] ? Math.min(Number(match[2]), end) : end;
      if (start > end || start >= stat.size) {res.writeHead(416);return res.end();}
      headers['Content-Range'] = `bytes ${start}-${end}/${stat.size}`; headers['Content-Length'] = end-start+1;
    }
    res.writeHead(req.headers.range ? 206 : 200, headers);
    if (req.method === 'HEAD') return res.end();
    fs.createReadStream(filename,{start,end}).on('error',()=>res.destroy()).pipe(res);
  } catch {res.writeHead(404);res.end();}
});
server.on('upgrade', (req, socket, head) => {
  if (!req.url.startsWith('/app/')) return socket.destroy();
  const upstream = net.connect(apiPort,'127.0.0.1',()=>{
    upstream.write(`${req.method} ${apiPath(req.url)} HTTP/${req.httpVersion}\r\n`);
    for(let i=0;i<req.rawHeaders.length;i+=2) upstream.write(`${req.rawHeaders[i]}: ${req.rawHeaders[i+1]}\r\n`);
    upstream.write('\r\n'); if(head.length) upstream.write(head);
    socket.pipe(upstream).pipe(socket);
  });
  upstream.on('error',()=>socket.destroy()); socket.on('error',()=>upstream.destroy()); socket.on('close',()=>upstream.destroy());
});
server.listen(port,'127.0.0.1',()=>console.log(`Hanyi local: http://127.0.0.1:${port}/`));
