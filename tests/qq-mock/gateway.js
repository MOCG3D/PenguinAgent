/**
 * QQ 模拟网关（MockGateway）
 * - HTTPS :8443  模拟 sandbox.api.sgroup.qq.com REST（access token / 发消息 / 面板）
 * - WS    :9001 模拟 QQ bot 网关协议（op 10 Hello → op 2 Identify → op 0 DISPATCH）
 *
 * 收到的所有"插件→腾讯"请求记入 requests.log（用例断言数据源）。
 * 用例注入：node inject.js '<事件 JSON 文件>' 或 node inject.js case1
 */
'use strict';
const https = require('https');
const fs = require('fs');
const path = require('path');
const { WebSocketServer } = require(process.env.WS_MODULE || '/tmp/qqmockenv/node_modules/ws');

const LOG = path.join(__dirname, 'requests.log');
const EVENTS_DIR = path.join(__dirname, 'events');
fs.writeFileSync(LOG, '');

const log = (line) => { fs.appendFileSync(LOG, line + '\n'); console.log('[mock]', line); };

/* ─────────────── HTTPS REST mock ─────────────── */
// 自签证书：首次运行自动生成（openssl），不再提交到仓库（test-only，非生产密钥）
function ensureCert() {
  const keyPath = path.join(__dirname, 'key.pem');
  const certPath = path.join(__dirname, 'cert.pem');
  if (fs.existsSync(keyPath) && fs.existsSync(certPath)) return { key: fs.readFileSync(keyPath), cert: fs.readFileSync(certPath) };
  const { execSync } = require('child_process');
  execSync(`openssl req -x509 -newkey rsa:2048 -keyout "${keyPath}" -out "${certPath}" -days 3650 -nodes -subj "/CN=127.0.0.1" -addext "subjectAltName=IP:127.0.0.1"`, { stdio: 'ignore' });
  console.log('[mock] 已自动生成自签证书 key.pem / cert.pem（仅本地测试用）');
  return { key: fs.readFileSync(keyPath), cert: fs.readFileSync(certPath) };
}
const server = https.createServer(ensureCert(), (req, res) => {
  let body = '';
  req.on('data', c => body += c);
  req.on('end', () => {
    log(`HTTP ${req.method} ${req.url} body=${body.slice(0, 400)}`);
    res.setHeader('Content-Type', 'application/json');
    if (req.url.includes('/app/getAppAccessToken')) {
      res.end(JSON.stringify({ access_token: 'MOCK-ACCESS-TOKEN', expires_in: 7200 }));
      return;
    }
    // 发消息/撤回/面板同步：全部记日志并回成功
    res.statusCode = 200;
    res.end(JSON.stringify({
      id: 'MOCKMSG' + Date.now(),
      timestamp: new Date().toISOString(),
      mock: true,
    }));
  });
});
server.listen(8443, () => console.log('[mock] HTTPS :8443 (sandbox.api.sgroup.qq.com)'));

/* ─────────────── WS 网关 mock ─────────────── */
const wss = new WebSocketServer({ port: 9001 });
let client = null;
let lastSeq = 1;

function dispatch(t, d) {
  if (!client) return console.log('[mock] 无连接，事件丢弃:', t);
  const payload = JSON.stringify({ op: 0, s: ++lastSeq, t, d });
  client.send(payload);
  log(`WS -> DISPATCH ${t}`);
}

wss.on('connection', (ws) => {
  client = ws;
  log('WS 客户端已连接');
  ws.send(JSON.stringify({ op: 10, d: { heartbeat_interval: 30000 } }));
  ws.on('message', (raw) => {
    const pack = JSON.parse(raw.toString());
    log(`WS <- op=${pack.op}${pack.t ? ' t=' + pack.t : ''}`);
    if (pack.op === 2) { // Identify
      ws.send(JSON.stringify({
        op: 0, s: ++lastSeq, t: 'READY',
        d: { version: 1, session_id: 'MOCK-SESSION', user: { id: 'MOCKBOT', app: { id: 'MOCKBOT' } } },
      }));
      log('WS -> READY（鉴权通过 token=' + (pack.d && pack.d.token ? 'present' : 'MISSING') + '）');
    }
    // op 1 心跳 → op 11 ACK（ws 内建自动回，无需显式？显式回保险）
    if (pack.op === 1) ws.send(JSON.stringify({ op: 11 }));
  });
  ws.on('close', () => { log('WS 客户端断开'); client = null; });
});
console.log('[mock] WS :9001');

/* ─────────────── 事件注入：watch events/ 目录（写入即注入，注入后文件被删） ─────────────── */
fs.mkdirSync(EVENTS_DIR, { recursive: true });
fs.watch(EVENTS_DIR, (kind, file) => {
  if (kind !== 'change' || !file) return;
  const full = path.join(EVENTS_DIR, file);
  try {
    const event = JSON.parse(fs.readFileSync(full, 'utf8'));
    dispatch(event.t, event.d);
  } catch (e) { console.log('[mock] 注入文件解析失败:', e.message); }
  try { fs.unlinkSync(full); } catch (e) { }
});
console.log('[mock] 事件目录监听: ' + EVENTS_DIR);
