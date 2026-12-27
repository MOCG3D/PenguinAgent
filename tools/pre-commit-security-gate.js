#!/usr/bin/env node
/**
 * ═══════════════════════════════════════════════════════════════
 *  提交安全门（Security Gate）—— 不过审查，任何提交都无法完成。
 *
 *  作为 git pre-commit 钩子安装：.git/hooks/pre-commit
 *  审查通过的唯一标志：输出文件 .work/security-gate-approved
 *  内含本次提交内容的 SHA-256 + 待提交文件清单哈希。
 *  任何文件改动（包括 git add/unadd）都会使审批失效，必须重新审查。
 * ═══════════════════════════════════════════════════════════════
 */
'use strict';
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { execSync } = require('child_process');

const ROOT = path.resolve(__dirname, '..');
const APPROVAL = path.join(ROOT, '.work', 'security-gate-approved');

/** 敏感信息模式：命中任何一个都算泄密（secret/token/password/私钥/内网地址等）。 */
const SECRET_PATTERNS = [
  { name: 'GitHub Token (ghp_/gho_/ghu_/ghs_)', re: /\bgh[pousr]_[A-Za-z0-9]{20,}/ },
  { name: 'Slack Token', re: /xox[baprs]-[A-Za-z0-9-]{10,}/ },
  { name: 'AWS Access Key', re: /\bAKIA[0-9A-Z]{16}\b/ },
  { name: '私钥块', re: /-----BEGIN (RSA |EC |DSA |OPENSSH |PGP )?PRIVATE KEY-----/ },
  { name: '通用密钥赋值', re: /\b(api[_-]?key|apikey|secret[_-]?key|access[_-]?key|client[_-]?secret)\b\s*[:=]\s*['"][A-Za-z0-9+/_-]{16,}['"]/i },
  { name: 'QQ AppSecret', re: /\bapp[_-]?secret\b\s*[:=]\s*['"][A-Za-z0-9]{16,}['"]/i },
  { name: 'Bearer Token', re: /\bBearer\s+[A-Za-z0-9._-]{24,}/ },
  { name: '数据库连接串', re: /\b(jdbc|mongodb(\+srv)?|postgres(ql)?|mysql):\/\/[^\s'"]+:[^\s'"]+@/i },
  { name: '通用 password 字面量', re: /\bpassword\b\s*[:=]\s*['"][^'"]{6,}['"]/i },
];

/** 白名单路径：测试夹具里的假密钥不算泄密。 */
const ALLOW_PREFIXES = ['deps/', '.work/', 'docs/qa-examples/'];
/** 只检查文本类扩展名。 */
const TEXT_EXT = /\.(java|kt|kts|js|mjs|cjs|ts|py|sh|yml|yaml|json|md|txt|xml|html|css|properties|gradle|toml|cfg|ini|conf|pem|p12|key|crt|env)$/;
const TEXT_BASENAMES = /^(plugin\.yml|config\.yml|ai\.yml|Dockerfile|Makefile|\.gitignore|Q&A\.md)$/i;

function fail(message) {
  console.error('\n╔══════════════════════════════════════════════════╗');
  console.error('║  ❌ 提交被安全门拦截（SECURITY GATE BLOCKED）      ║');
  console.error('╚══════════════════════════════════════════════════╝');
  console.error(message);
  console.error('\n➤ 解除方式：修复问题后运行  node tools/pre-commit-security-gate.js --approve\n');
  process.exit(1);
}

/** 收集当前暂存区文件清单与内容指纹。 */
function stagedState() {
  let out;
  try {
    out = execSync('git diff --cached --name-only', { cwd: ROOT, encoding: 'utf8' });
  } catch (e) {
    fail('无法读取暂存区：' + e.message);
  }
  const files = out.split('\n').map(s => s.trim()).filter(Boolean);
  const hash = crypto.createHash('sha256');
  for (const f of files.slice().sort()) {
    hash.update(f + '\n');
    const full = path.join(ROOT, f);
    if (fs.existsSync(full)) hash.update(crypto.createHash('sha256').update(fs.readFileSync(full)).digest('hex'));
  }
  return { files, fingerprint: hash.digest('hex') };
}

/** 泄密扫描：只扫本次暂存的文件。 */
function scanSecrets(files) {
  const hits = [];
  for (const f of files) {
    if (ALLOW_PREFIXES.some(p => f.startsWith(p))) continue;
    if (!TEXT_EXT.test(f) && !TEXT_BASENAMES.test(f)) continue;
    const full = path.join(ROOT, f);
    if (!fs.existsSync(full)) continue;
    let content;
    try { content = fs.readFileSync(full, 'utf8'); } catch (e) { continue; }
    const lines = content.split('\n');
    for (let i = 0; i < lines.length; i++) {
      for (const p of SECRET_PATTERNS) {
        if (p.re.test(lines[i])) hits.push(`  ${f}:${i + 1}  [${p.name}]  ${lines[i].trim().slice(0, 90)}`);
      }
    }
  }
  return hits;
}

/** 主流程。 */
const mode = process.argv[2] || '';
const staged = stagedState();

if (mode === '--approve') {
  // 审查通过：先跑一次扫描，零命中才签发审批
  const hits = scanSecrets(staged.files);
  if (hits.length) {
    console.error('审查未通过——暂存内容中检测到疑似泄密内容：\n' + hits.join('\n'));
    console.error('\n修复后（或确认全部为测试夹具后加入 ALLOW_PREFIXES）再运行 --approve。');
    process.exit(1);
  }
  fs.mkdirSync(path.dirname(APPROVAL), { recursive: true });
  fs.writeFileSync(APPROVAL, JSON.stringify({
    approvedAt: new Date().toISOString(),
    fingerprint: staged.fingerprint,
    files: staged.files,
  }, null, 2));
  console.log('✅ 安全审查通过并签发（' + staged.files.length + ' 个暂存文件）。现在可以 git commit。');
  process.exit(0);
}

// 提交路径：验证审批存在、指纹匹配、然后再次扫描
if (!fs.existsSync(APPROVAL)) {
  fail('未找到安全审查签发（.work/security-gate-approved 不存在）。\n➤ 运行  node tools/pre-commit-security-gate.js --approve  完成审查。');
}
let approval;
try { approval = JSON.parse(fs.readFileSync(APPROVAL, 'utf8')); } catch (e) { fail('审批文件损坏，请重新审查。'); }
if (approval.fingerprint !== staged.fingerprint) {
  fail('暂存内容与审查签发不一致（有新改动未重新审查）。\n➤ 重新运行  node tools/pre-commit-security-gate.js --approve');
}
const hits = scanSecrets(staged.files);
if (hits.length) {
  fail('泄密扫描发现：\n' + hits.join('\n') + '\n（签发存在但内容含疑似泄密——一律拦截）');
}
console.log('✅ 安全门通过（指纹匹配 + 泄密扫描零命中，' + staged.files.length + ' 文件）。');
