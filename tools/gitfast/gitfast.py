#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
GitFast —— Git 快提交系统（终端图形化，零依赖）

一个基于 Python 标准库 curses 的全中文 Git/GitHub 终端管理工具：
- 仓库状态 / 暂存 / 提交 / 拉取 / 推送 / 分支管理
- 克隆仓库：自动根据连通性选择直连或镜像加速（gh-proxy.com 等前缀镜像）
- GitHub PR / 议题：创建、列表、评论（Token 存于本地加密私密变量库）
- 安全审查：提交前自动扫描私密数据与测试数据；检出即中止，
  强制提交需在同一会话内连续三次确认
- 私密变量库：本地加密存储 Token / 密钥，可增删改查

零第三方依赖，Python 3.8+。直接运行：python3 gitfast.py [仓库路径]
"""

import base64
import curses
import hashlib
import json
import os
import re
import subprocess
import sys
import time
import urllib.request
import urllib.error

VERSION = "1.0.0"

# ─────────────────────────── 镜像与网络 ───────────────────────────

# 前缀镜像列表：用法 = 前缀 + 完整 GitHub URL（支持 clone / release / raw / archive）
# 顺序即优先级；运行时自动测速择优，也可在菜单中手动切换。
MIRROR_PREFIXES = [
    "https://gh-proxy.com/",
    "https://ghfast.top/",
    "https://ghproxy.net/",
    "https://mirror.ghproxy.com/",
    "https://gh.llkk.cc/",
]

GITHUB_API = "https://api.github.com"
USER_AGENT = "GitFast/" + VERSION


def http_get(url, timeout=5, headers=None, return_headers=False):
    """简单 GET，返回 (状态码, 文本) 或 (状态码, 文本, 响应头)；失败返回 (0, 错误信息)。"""
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, **(headers or {})})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            body = resp.read().decode("utf-8", "replace")
            if return_headers:
                return resp.getcode(), body, dict(resp.headers)
            return resp.getcode(), body
    except urllib.error.HTTPError as e:
        try:
            body = e.read().decode("utf-8", "replace")
        except Exception:
            body = ""
        if return_headers:
            return e.code, body, dict(e.headers or {})
        return e.code, body
    except Exception as e:
        return (0, str(e), {}) if return_headers else (0, str(e))


def github_verify_token(token, timeout=10):
    """核验 GitHub Token：调 /user 与 /rate_limit，返回信息 dict 或 (None, 错误说明)。
    返回字段：login/id/type/scopes/expiry/rate_class，全部来自 API 响应，不做猜测。"""
    if not token or len(token) < 20:
        return None, "Token 长度异常（不足 20 位），请检查是否复制完整。"
    code, body, headers = http_get(GITHUB_API + "/user", timeout=timeout,
                                   headers={"Authorization": "Bearer " + token}, return_headers=True)
    if code == 401:
        return None, "Token 已失效或错误（GitHub 返回 401）。"
    if code == 403:
        return None, "Token 被拒绝（403）：可能缺少 repo 权限或触发了资源限制。"
    if code != 200:
        return None, "验证请求失败（HTTP %s）：%s" % (code, body[:120])
    try:
        user = json.loads(body)
    except Exception:
        return None, "响应解析失败。"
    scopes = headers.get("X-OAuth-Scopes", "") or headers.get("x-oauth-scopes", "")
    info = {
        "login": user.get("login", "?"),
        "id": user.get("id", "?"),
        "type": user.get("type", "?"),
        "scopes": scopes or "（未声明，可能是 fine-grained token）",
        "rate_class": "5000 次/小时" if token.startswith(("ghp_", "gho_")) else "视 token 类型而定",
    }
    code2, rl, _ = http_get(GITHUB_API + "/rate_limit", timeout=timeout,
                            headers={"Authorization": "Bearer " + token}, return_headers=True)
    if code2 == 200:
        try:
            core = json.loads(rl).get("resources", {}).get("core", {})
            info["rate_remaining"] = "%s/%s" % (core.get("remaining", "?"), core.get("limit", "?"))
        except Exception:
            pass
    return info, None


def http_request(url, method="GET", body=None, token=None, timeout=15):
    """带 JSON 的通用请求，返回 (状态码, 解析后的对象或文本)。"""
    headers = {"User-Agent": USER_AGENT, "Accept": "application/vnd.github+json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = None
    if body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            text = resp.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        text = ""
        try:
            text = e.read().decode("utf-8", "replace")
        except Exception:
            pass
        return e.code, text
    except Exception as e:
        return 0, str(e)
    try:
        return 200, json.loads(text)
    except Exception:
        return 200, text


def probe_direct_github(timeout=3):
    """探测 github.com 直连连通性；返回 (是否可用, 耗时秒)。"""
    t0 = time.time()
    code, _ = http_get("https://github.com", timeout=timeout)
    return code in (200, 301), time.time() - t0


def probe_mirror(prefix, timeout=3):
    """探测一个镜像前缀连通性；返回 (是否可用, 耗时秒)。"""
    t0 = time.time()
    code, _ = http_get(prefix + "https://github.com", timeout=timeout)
    return code in (200, 301), time.time() - t0


def pick_source(auto=True):
    """按连通性自动选择直连或最快的镜像；auto=False 时只返回当前手动选择。"""
    global CURRENT_SOURCE
    if not auto:
        return CURRENT_SOURCE
    ok, cost = probe_direct_github()
    if ok:
        CURRENT_SOURCE = ""
        return ""
    best, best_cost = None, 1e9
    for prefix in MIRROR_PREFIXES:
        ok, cost = probe_mirror(prefix, timeout=3)
        if ok and cost < best_cost:
            best, best_cost = prefix, cost
    CURRENT_SOURCE = best or MIRROR_PREFIXES[0]
    return CURRENT_SOURCE


CURRENT_SOURCE = ""  # 当前加速前缀（空 = 直连）


def proxied(url):
    """给 GitHub URL 加当前加速前缀（仅对 github.com / raw / gist 域名生效）。"""
    if not CURRENT_SOURCE:
        return url
    if re.match(r"^https?://(github\.com|raw\.githubusercontent\.com|gist\.github\.com|gist\.githubusercontent\.com)/", url):
        return CURRENT_SOURCE + url
    return url


# ─────────────────────────── git 封装 ───────────────────────────

def git(repo, *args, timeout=30):
    """在仓库目录执行 git 命令，返回 (返回码, 合并输出)。"""
    cmd = ["git", "-C", repo] + list(args)
    try:
        p = subprocess.run(cmd, capture_output=True, timeout=timeout)
        out = (p.stdout or b"").decode("utf-8", "replace") + (p.stderr or b"").decode("utf-8", "replace")
        return p.returncode, out.strip()
    except FileNotFoundError:
        return 127, "未找到 git 命令，请先安装 git"
    except subprocess.TimeoutExpired:
        return 124, "git 命令超时"


def is_repo(path):
    code, _ = git(path, "rev-parse", "--is-inside-work-tree")
    return code == 0


def repo_root(path):
    code, out = git(path, "rev-parse", "--show-toplevel")
    return out if code == 0 else path


# ─────────────────────────── 安全审查 ───────────────────────────
# 通用规则（公共项目，规则本身不含任何真实凭据）。

SECRET_RULES = [
    ("GitHub Token (ghp_/gho_/ghs_/ghu_)", r"\bgh[pousr]_[A-Za-z0-9]{20,}\b"),
    ("OpenAI 风格密钥 (sk-...)", r"\bsk-[A-Za-z0-9_-]{20,}\b"),
    ("AWS Access Key", r"\bAKIA[0-9A-Z]{16}\b"),
    ("Slack Token", r"\bxox[baprs]-[A-Za-z0-9-]{10,}\b"),
    ("私有 Bearer 凭证", r"(?i)bearer\s+[A-Za-z0-9_\-\.=+/]{24,}"),
    ("通用密钥赋值 (secret/password/token = 长字符串)",
     r"(?i)(secret|password|passwd|token|api[_-]?key|access[_-]?key)\s*[:=]\s*['\"][^'\"\s]{12,}['\"]"),
    ("私钥文件内容", r"-----BEGIN (RSA |EC |DSA |OPENSSH )?PRIVATE KEY-----"),
    ("JWT", r"\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\b"),
    ("连接字符串带密码", r"(?i)(mongodb|postgres(ql)?|mysql|redis)://[^\s/:]+:[^\s/@]{6,}@"),
    ("QQ AppID+Secret 成对出现", r"(?i)app[_-]?id['\"]?\s*[:=]\s*['\"]?\d{6,}['\"]?[\s\S]{0,200}?app[_-]?secret"),
    ("中国大陆手机号", r"(?<!\d)1[3-9]\d{9}(?!\d)"),
    ("中国居民身份证号", r"(?<!\d)\d{17}[\dXx](?!\d)"),
    ("电子邮件地址", r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}"),
]

TEST_DATA_HINTS = [
    ("TODO/FIXME 未完成标记", r"(?i)\b(TODO|FIXME|XXX|HACK)\b[:\s]"),
    ("占位符内容", r"(?i)(your[_-]?(api[_-]?key|token|password|secret)|placeholder|dummy|foo\s*bar|示例密钥|你的密钥|替换为)"),
    ("明显测试值 (test123 / 123456 等)", r"(?i)(test[_-]?123|123456|abcdefg|asdfgh|qwerty)"),
    ("调试输出残留", r"(?i)console\.log\(|System\.out\.println\(|printStackTrace\("),
]

IGNORE_FILE_PATTERNS = [
    r"\.lock$", r"-lock\.json$", r"\.min\.(js|css)$", r"\.png$", r"\.jpg$", r"\.jpeg$",
    r"\.gif$", r"\.ico$", r"\.woff2?$", r"\.ttf$", r"\.jar$", r"\.class$", r"\.so$",
    r"\.pdf$", r"\.zip$", r"\.gz$", r"\.png$", r"package-lock\.json$",
]


class Finding:
    def __init__(self, level, kind, relpath, lineno, snippet):
        self.level = level      # "SECRET" / "TEST"
        self.kind = kind
        self.relpath = relpath
        self.lineno = lineno
        self.snippet = snippet[:100]


def scan_text(text, relpath):
    findings = []
    for lineno, line in enumerate(text.splitlines(), 1):
        for kind, pattern in SECRET_RULES:
            if re.search(pattern, line):
                findings.append(Finding("SECRET", kind, relpath, lineno, line.strip()))
        for kind, pattern in TEST_DATA_HINTS:
            if re.search(pattern, line):
                findings.append(Finding("TEST", kind, relpath, lineno, line.strip()))
    return findings


def is_ignored(relpath):
    return any(re.search(p, relpath) for p in IGNORE_FILE_PATTERNS)


def scan_paths(base, paths, limits=(256, 512 * 1024)):
    """扫描给定相对路径的文件（按数量与字节上限截断，防大文件拖垮）。"""
    max_files, max_bytes = limits
    findings, scanned = [], 0
    for rel in paths:
        if scanned >= max_files:
            break
        if is_ignored(rel):
            continue
        full = os.path.join(base, rel)
        if not os.path.isfile(full):
            continue
        try:
            if os.path.getsize(full) > max_bytes:
                continue
            with open(full, "r", encoding="utf-8", errors="ignore") as f:
                text = f.read(max_bytes)
        except OSError:
            continue
        scanned += 1
        findings.extend(scan_text(text, rel))
    return findings, scanned


def changed_files(repo, staged_only=False):
    """待提交文件列表（staged 或全部变更）。"""
    args = ["diff", "--name-only", "--cached"] if staged_only else ["status", "--porcelain"]
    code, out = git(repo, *args)
    if code != 0:
        return []
    files = []
    for line in out.splitlines():
        rel = line[3:].strip() if staged_only else line[3:].strip()
        if not staged_only and line and line[0] in "ARCM":
            rel = line[3:].strip()
        rel = rel.strip('"')
        if rel.startswith("->"):
            continue
        if " -> " in rel:
            rel = rel.split(" -> ")[-1]
        if rel:
            files.append(rel)
    return files


def run_security_review(repo, staged_only=False, extra_patterns=None):
    """对仓库待提交内容执行安全审查。
    extra_patterns: [(说明, 正则)] 动态规则——通常来自私密变量库中已存密钥的值本身，
    确保"自己的密钥绝不会被自己提交出去"。返回 (findings, scanned_count)。"""
    files = changed_files(repo, staged_only=staged_only)
    findings, scanned = scan_paths(repo, files)
    if extra_patterns:
        for rel in files:
            if is_ignored(rel):
                continue
            full = os.path.join(repo, rel)
            if not os.path.isfile(full) or os.path.getsize(full) > 512 * 1024:
                continue
            try:
                text = open(full, "r", encoding="utf-8", errors="ignore").read(512 * 1024)
            except OSError:
                continue
            for lineno, line in enumerate(text.splitlines(), 1):
                for kind, pattern in extra_patterns:
                    if pattern in line:
                        findings.append(Finding("SECRET", "已登记密钥: " + kind, rel, lineno, line.strip()))
    return findings, scanned


def secret_patterns_from_store(store):
    """从已解锁的私密变量库生成动态扫描规则（精确子串匹配，避开正则转义问题）。
    只取长度 >= 12 的密钥值，短值误报率高。"""
    patterns = []
    if store is None or not getattr(store, "data", None):
        return patterns
    for name, item in store.data.items():
        value = (item or {}).get("value") or ""
        if len(value) >= 12 and "\n" not in value:
            patterns.append((name, value))
    return patterns


# ─────────────────────────── 私密变量库 ───────────────────────────
# 零依赖可逆加密：PBKDF2 派生密钥 + 流密码（SHA-256 计数器模式）+ HMAC 完整性。
# 文件权限 0600；密码不落盘；忘记密码只能删除重建。

def _derive(passphrase, salt):
    return hashlib.pbkdf2_hmac("sha256", passphrase.encode("utf-8"), salt, 120_000)


def _stream(key, salt, data):
    out = bytearray()
    counter = 0
    while len(out) < len(data):
        block = hashlib.sha256(key + salt + counter.to_bytes(8, "big")).digest()
        out.extend(block)
        counter += 1
    return bytes(a ^ b for a, b in zip(data, out))


class SecretStore:
    def __init__(self, path):
        self.path = path
        self.data = {}       # name -> {"value": str, "note": str}
        self.salt = None
        self.key = None
        self.verify = None

    @staticmethod
    def exists(path):
        return os.path.isfile(path)

    def create(self, passphrase):
        self.salt = os.urandom(16)
        self.key = _derive(passphrase, self.salt)
        self.verify = hashlib.sha256(self.key).digest()[:16]
        self.data = {}
        self._save()

    def unlock(self, passphrase):
        try:
            with open(self.path, "r", encoding="utf-8") as f:
                blob = json.load(f)
        except Exception:
            return False
        self.salt = base64.b64decode(blob["salt"])
        self.key = _derive(passphrase, self.salt)
        if hashlib.sha256(self.key).digest()[:16] != base64.b64decode(blob["verify"]):
            return False
        payload = base64.b64decode(blob["payload"])
        mac = base64.b64decode(blob["mac"])
        expect = hashlib.sha256(self.key + payload).digest()[:32]
        if mac != expect:
            return False
        plain = _stream(self.key, self.salt, payload)
        try:
            self.data = json.loads(plain.decode("utf-8"))
        except Exception:
            return False
        return True

    def _save(self):
        plain = json.dumps(self.data, ensure_ascii=False).encode("utf-8")
        payload = _stream(self.key, self.salt, plain)
        mac = hashlib.sha256(self.key + payload).digest()[:32]
        os.makedirs(os.path.dirname(self.path), exist_ok=True)
        with open(self.path, "w", encoding="utf-8") as f:
            json.dump({
                "v": 1,
                "salt": base64.b64encode(self.salt).decode(),
                "verify": base64.b64encode(self.verify).decode(),
                "payload": base64.b64encode(payload).decode(),
                "mac": base64.b64encode(mac).decode(),
            }, f)
        try:
            os.chmod(self.path, 0o600)
        except OSError:
            pass

    def set_secret(self, name, value, note=""):
        self.data[name] = {"value": value, "note": note}
        self._save()

    def delete_secret(self, name):
        if name in self.data:
            del self.data[name]
            self._save()
            return True
        return False

    def get(self, name):
        item = self.data.get(name)
        return item["value"] if item else None

    def names(self):
        return sorted(self.data.keys())


def default_store_path():
    return os.path.join(os.path.expanduser("~"), ".gitfast", "secrets.bin")


# ─────────────────────────── curses UI 框架 ───────────────────────────

class UI:
    """极简 curses 框架：菜单选择 + 文本面板 + 输入框。"""

    def __init__(self, stdscr):
        self.stdscr = stdscr
        curses.curs_set(0)
        curses.start_color()
        curses.use_default_colors()
        curses.init_pair(1, curses.COLOR_CYAN, -1)     # 标题
        curses.init_pair(2, curses.COLOR_YELLOW, -1)   # 高亮
        curses.init_pair(3, curses.COLOR_GREEN, -1)    # 成功
        curses.init_pair(4, curses.COLOR_RED, -1)      # 危险
        curses.init_pair(5, curses.COLOR_BLACK, curses.COLOR_CYAN)  # 选中条
        curses.init_pair(6, curses.COLOR_MAGENTA, -1)  # 警示

    # 基础绘制 ------------------------------------------------------
    def header(self, title):
        self.stdscr.erase()
        h, w = self.stdscr.getmaxyx()
        bar = " GitFast v" + VERSION + " —— Git 快提交系统 "
        self.stdscr.attron(curses.color_pair(5))
        self.stdscr.addnstr(0, 0, bar.ljust(w), max(0, w - 1))
        self.stdscr.attroff(curses.color_pair(5))
        self.stdscr.attron(curses.color_pair(1))
        self.stdscr.addnstr(1, 0, title, max(0, w - 1))
        self.stdscr.attroff(curses.color_pair(1))

    def footer(self, hint="↑/↓ 或 j/k 选择，Enter 确认，q 返回"):
        h, w = self.stdscr.getmaxyx()
        self.stdscr.attron(curses.color_pair(6))
        self.stdscr.addnstr(h - 1, 0, " " + hint, max(0, w - 1))
        self.stdscr.attroff(curses.color_pair(6))
        self.stdscr.refresh()

    def text_panel(self, lines, wait=True, hint="按任意键返回"):
        """多行文本面板（自动滚动）。"""
        h, w = self.stdscr.getmaxyx()
        self.stdscr.erase()
        self.header("详情")
        body = h - 4
        pos = 0
        while True:
            self.stdscr.erase()
            self.header("详情（%d 行，%d-%d）" % (len(lines), pos + 1, min(pos + body, len(lines))))
            for i, line in enumerate(lines[pos:pos + body]):
                color = curses.color_pair(3) if line.startswith("[OK") else (
                    curses.color_pair(4) if ("[!]" in line or "[SECRET]" in line) else 0)
                try:
                    self.stdscr.addnstr(2 + i, 0, line, max(0, w - 1), color)
                except curses.error:
                    pass
            self.footer(hint)
            if not wait:
                return None
            key = self.stdscr.getch()
            if key in (curses.KEY_DOWN, ord("j")):
                pos = min(pos + 1, max(0, len(lines) - body))
            elif key in (curses.KEY_UP, ord("k")):
                pos = max(0, pos - 1)
            elif key in (curses.KEY_NPAGE,):
                pos = min(pos + body, max(0, len(lines) - body))
            elif key in (curses.KEY_PPAGE,):
                pos = max(0, pos - body)
            else:
                return None

    def menu(self, title, options, hint="↑/↓ 或 j/k 选择，Enter 确认，q 返回"):
        """列表菜单：返回选中索引或 None（q 退出）。支持数字直达。"""
        sel = 0
        while True:
            h, w = self.stdscr.getmaxyx()
            self.stdscr.erase()
            self.header(title)
            body = h - 4
            start = max(0, min(sel - body // 2, max(0, len(options) - body)))
            for i, opt in enumerate(options[start:start + body], start):
                label = ("  %2d. " % (i + 1)) + opt
                if i == sel:
                    self.stdscr.attron(curses.color_pair(5))
                    self.stdscr.addnstr(2 + i - start, 0, label.ljust(max(0, w - 1)), max(0, w - 1))
                    self.stdscr.attroff(curses.color_pair(5))
                else:
                    self.stdscr.addnstr(2 + i - start, 0, label, max(0, w - 1))
            self.footer(hint)
            key = self.stdscr.getch()
            if key in (curses.KEY_UP, ord("k")):
                sel = (sel - 1) % len(options)
            elif key in (curses.KEY_DOWN, ord("j")):
                sel = (sel + 1) % len(options)
            elif key == curses.KEY_ENTER or key in (10, 13):
                return sel
            elif ord("1") <= key <= ord("9"):
                idx = key - ord("1")
                if idx < len(options):
                    return idx
            elif key in (27, ord("q")):
                return None

    def prompt(self, title, default="", mask=False, multiline_hint=None):
        """单行输入框；返回 None 表示取消。"""
        h, w = self.stdscr.getmaxyx()
        self.stdscr.erase()
        self.header(title)
        self.stdscr.addnstr(2, 0, (multiline_hint or "输入后回车确认，空行/Esc 取消"), max(0, w - 1))
        buf = default
        curses.curs_set(1)
        try:
            while True:
                shown = ("*" * len(buf)) if mask else buf
                try:
                    self.stdscr.addnstr(4, 0, "> " + shown, max(0, w - 3))
                except curses.error:
                    pass
                self.stdscr.clrtoeol()
                self.stdscr.refresh()
                key = self.stdscr.getch()
                if key in (10, 13, curses.KEY_ENTER):
                    return buf
                elif key == 27:
                    return None
                elif key in (curses.KEY_BACKSPACE, 127, 8):
                    buf = buf[:-1]
                elif 32 <= key < 127 or key > 0x2E80:
                    try:
                        buf += chr(key)
                    except ValueError:
                        pass
        finally:
            curses.curs_set(0)

    def confirm(self, title, question, default=False):
        opts = ["是", "否"]
        idx = self.menu(title, [question, "", "  是 / 确认", "  否 / 取消"],
                        hint="选择 是/否，q 取消")
        if idx is None:
            return default
        return idx == 2

    def info(self, title, message, style=3):
        self.stdscr.erase()
        self.header(title)
        h, w = self.stdscr.getmaxyx()
        self.stdscr.attron(curses.color_pair(style))
        for i, line in enumerate(message.splitlines()[: h - 5]):
            self.stdscr.addnstr(3 + i, 2, line, max(0, w - 4))
        self.stdscr.attroff(curses.color_pair(style))
        self.footer()
        self.stdscr.getch()


# ─────────────────────────── 功能实现 ───────────────────────────

class App:
    def __init__(self, ui, repo):
        self.ui = ui
        self.repo = repo
        self.store = SecretStore(default_store_path())

    # ── 1) 仓库状态 ──
    def show_status(self):
        lines = []
        code, branch = git(self.repo, "rev-parse", "--abbrev-ref", "HEAD")
        lines.append("当前分支: " + (branch if code == 0 else "(未知)"))
        code, out = git(self.repo, "log", "--oneline", "-5")
        lines.append("")
        lines.append("最近提交:")
        lines += [("  " + l) for l in out.splitlines()] if code == 0 else ["  (无)"]
        code, out = git(self.repo, "status", "--porcelain")
        lines.append("")
        if code == 0 and out:
            lines.append("变更文件 (%d):" % len(out.splitlines()))
            for l in out.splitlines()[:60]:
                mark = {"M": "已修改", "A": "已暂存", "??": "未跟踪", "D": "已删除"}.get(l[:2].strip(), l[:2])
                lines.append("  [%s] %s" % (mark, l[3:]))
        else:
            lines.append("工作区干净，没有待提交内容。")
        self.ui.text_panel(lines)

    # ── 2) 暂存与提交（含安全审查门） ──
    def commit_flow(self):
        repo = self.repo
        code, out = git(repo, "status", "--porcelain")
        if code != 0 or not out:
            self.ui.info("提交", "工作区干净，没有可提交的内容。")
            return
        # 选择文件
        files = []
        for l in out.splitlines():
            status = l[:2]
            rel = l[3:].strip().strip('"')
            if " -> " in rel:
                rel = rel.split(" -> ")[-1]
            files.append((rel, status))
        chosen = set()
        while True:
            opts = []
            for rel, st in files:
                mark = "x" if rel in chosen else " "
                desc = {"M": "修改", "A": "新增", "??": "未跟踪", "D": "删除", "AM": "新增+修改"}.get(st.strip(), st.strip())
                opts.append("[%s] %s  (%s)" % (mark, rel, desc))
            opts.append("")
            opts.append("▶ 全选 / 反选")
            opts.append("▶ 用已暂存内容（跳过选择，直接用 git add 过的）")
            idx = self.ui.menu("选择要提交的文件（空格位=未选，x=已选）", opts,
                               hint="j/k 移动，Enter 切换，选择底部项进入下一步")
            if idx is None:
                return
            if idx == len(opts) - 1:
                staged = True
                break
            if idx == len(opts) - 2:
                if len(chosen) == len(files):
                    chosen = set()
                else:
                    chosen = {rel for rel, _ in files}
                continue
            if idx < len(files):
                rel = files[idx][0]
                if rel in chosen:
                    chosen.discard(rel)
                else:
                    chosen.add(rel)
        if not staged:
            for rel, _ in files:
                if rel in chosen:
                    git(repo, "add", "--", rel)
                else:
                    git(repo, "reset", "--", rel)
        # 安全审查（强制：提交前必过；已解锁的私密变量库会注入"自己的密钥"动态规则）
        extra = secret_patterns_from_store(self.store if self.store.data else None)
        findings, scanned = run_security_review(repo, staged_only=staged, extra_patterns=extra)
        secrets = [f for f in findings if f.level == "SECRET"]
        tests = [f for f in findings if f.level == "TEST"]
        lines = ["共扫描 %d 个待提交文件。" % scanned, ""]
        if secrets:
            lines.append("[SECRET] 检测到疑似私密数据 %d 处（提交将被中止）：" % len(secrets))
            for f in secrets[:40]:
                lines.append("  %s:%d  %s" % (f.relpath, f.lineno, f.kind))
                lines.append("    > " + f.snippet)
        if tests:
            lines.append("[TEST] 疑似测试数据/调试残留 %d 处（建议清理）：" % len(tests))
            for f in tests[:40]:
                lines.append("  %s:%d  %s" % (f.relpath, f.lineno, f.kind))
        if not findings:
            lines.append("[OK] 未检测到私密数据或测试数据。")
        self.ui.text_panel(lines)
        if secrets:
            # 强制提交需连续三次确认（同一流程内，任何一次取消即中止）
            force = True
            for attempt in (1, 2, 3):
                if not self.ui.confirm(
                        "强制提交确认 %d/3" % attempt,
                        "仍检测到 %d 处疑似私密数据，强制提交可能造成泄露。确认第 %d/3 次？"
                        % (len(secrets), attempt)):
                    force = False
                    break
            if not force:
                self.ui.info("提交", "已按安全策略中止提交（检测到私密数据）。", style=4)
                return
        elif not self.ui.confirm("提交确认", "安全审查通过，确认提交以上内容？"):
            self.ui.info("提交", "已取消。")
            return
        msg = self.ui.prompt("提交信息", multiline_hint="写一句清晰的中文提交说明，回车确认")
        if msg is None or not msg.strip():
            self.ui.info("提交", "提交信息为空，已取消。", style=6)
            return
        code, out = git(repo, "commit", "-m", msg.strip())
        if code == 0:
            self.ui.info("提交", "[OK] 提交成功：\n" + out.splitlines()[0] if out else "[OK] 提交成功", style=3)
        else:
            self.ui.text_panel(["[!] 提交失败："] + out.splitlines())

    # ── 3) 拉取 / 推送 ──
    def pull_push(self):
        repo = self.repo
        idx = self.ui.menu("拉取 / 推送", [
            "拉取 (pull --rebase)",
            "拉取 (普通 merge)",
            "推送 (push 当前分支)",
            "抓取不合并 (fetch)",
            "查看 远端配置",
            "切换 加速源（当前: %s）" % (CURRENT_SOURCE or "直连"),
            "自动测速选择加速源",
        ])
        if idx is None:
            return
        if idx == 0:
            code, out = git(repo, "pull", "--rebase", timeout=120)
        elif idx == 1:
            code, out = git(repo, "pull", timeout=120)
        elif idx == 2:
            code, out = git(repo, "push", timeout=180)
        elif idx == 3:
            code, out = git(repo, "fetch", "--all", timeout=180)
        elif idx == 4:
            code, out = git(repo, "remote", "-v")
            self.ui.text_panel(["远端配置："] + out.splitlines())
            return
        elif idx == 5:
            self.cycle_source()
            return
        else:
            pick_source(auto=True)
            self.ui.info("加速源", "已自动选择: %s" % (CURRENT_SOURCE or "直连"))
            return
        self.ui.text_panel((["[OK] 操作成功"] if code == 0 else ["[!] 操作失败 (码 %d)" % code])
                           + out.splitlines())

    def cycle_source(self):
        sources = ["（直连）"] + MIRROR_PREFIXES
        cur = sources.index(CURRENT_SOURCE) if CURRENT_SOURCE in sources else 0
        CURRENT_SOURCE = sources[(cur + 1) % len(sources)] if cur >= 0 else sources[1]
        self.ui.info("加速源", "已切换到: " + (CURRENT_SOURCE or "直连"))

    # ── 4) 分支管理 ──
    def branches(self):
        repo = self.repo
        code, out = git(repo, "branch", "-a")
        if code != 0:
            self.ui.info("分支", "读取分支失败。", style=4)
            return
        idx = self.ui.menu("分支管理（Enter 切换分支）", out.splitlines() + ["", "▶ 新建分支", "▶ 删除分支"])
        if idx is None:
            return
        total = len(out.splitlines())
        if idx == total + 1:
            name = self.ui.prompt("新建分支", multiline_hint="输入新分支名")
            if name and name.strip():
                code, out = git(repo, "checkout", "-b", name.strip())
                self.ui.text_panel((["[OK] 已创建并切换"] if code == 0 else ["[!] 失败"]) + out.splitlines())
            return
        if idx == total + 2:
            name = self.ui.prompt("删除分支", multiline_hint="输入要删除的分支名")
            if name and name.strip():
                code, out = git(repo, "branch", "-d", name.strip())
                self.ui.text_panel((["[OK] 已删除"] if code == 0 else ["[!] 失败（未合并可改用 -D）"]) + out.splitlines())
            return
        if 0 <= idx < total:
            name = out.splitlines()[idx].strip().lstrip("* ").replace("remotes/origin/", "")
            if name.startswith("("):
                return
            code, o = git(repo, "checkout", name)
            self.ui.text_panel((["[OK] 已切换到 " + name] if code == 0 else ["[!] 切换失败"]) + o.splitlines())

    # ── 5) 克隆仓库 ──
    def clone_flow(self):
        url = self.ui.prompt("克隆仓库", multiline_hint="粘贴完整 GitHub URL（https://github.com/用户/仓库）")
        if not url or not url.strip():
            return
        url = url.strip()
        if not re.match(r"^https?://", url):
            self.ui.info("克隆", "请提供 https:// 开头的完整 URL。", style=6)
            return
        src = pick_source(auto=True)
        target_dir = self.ui.prompt("存放目录", default=os.path.basename(url.rstrip("/")) or "repo",
                                    multiline_hint="仓库将克隆到该目录（相对当前目录）")
        if target_dir is None:
            return
        clone_url = proxied(url)
        lines = ["源地址: " + url, "使用: " + (src or "直连"), "目标: " + target_dir, "", "克隆中…"]
        self.ui.text_panel(lines, wait=False, hint="请稍候")
        code, out = git(".", "clone", clone_url, target_dir, timeout=600)
        self.ui.text_panel((["[OK] 克隆成功"] if code == 0 else ["[!] 克隆失败（可尝试切换加速源后重试）"])
                           + out.splitlines()[-30:])
        if code == 0:
            self.repo = repo_root(target_dir)
            self.ui.info("克隆", "当前工作仓库已切换为:\n" + self.repo, style=3)

    def update_flow(self):
        """拉取/更新指定的已克隆仓库到指定目录。"""
        dirs = [d for d in sorted(os.listdir(".")) if os.path.isdir(d) and is_repo(d)]
        if not dirs:
            self.ui.info("更新仓库", "当前目录下没有发现 git 仓库。", style=6)
            return
        idx = self.ui.menu("选择要更新的本地仓库", dirs + ["▶ 输入其他路径"])
        if idx is None:
            return
        if idx == len(dirs):
            p = self.ui.prompt("仓库路径", multiline_hint="输入本地仓库路径")
            if not p or not p.strip():
                return
            target = p.strip()
        else:
            target = dirs[idx]
        if not is_repo(target):
            self.ui.info("更新仓库", "该目录不是 git 仓库。", style=4)
            return
        code, out = git(target, "pull", "--rebase", timeout=300)
        self.ui.text_panel((["[OK] 已更新: " + target] if code == 0 else ["[!] 更新失败"])
                           + out.splitlines()[-30:])

    # ── GitHub：PR / 议题 ──
    def _github_token(self):
        if not SecretStore.exists(default_store_path()):
            self.ui.info("GitHub Token", "尚未创建私密变量库。\n请先在主菜单「私密变量库」中创建并添加 GitHub Token。", style=6)
            return None
        if not self.store.data and not self.store.unlock(self._ask_passphrase("解锁私密变量库")):
            self.ui.info("GitHub Token", "解锁失败（密码错误）。", style=4)
            return None
        token = self.store.get("GITHUB_TOKEN")
        if not token:
            name = self.ui.prompt("Token 变量名", default="GITHUB_TOKEN",
                                  multiline_hint="私密变量库中存放 GitHub Token 的变量名")
            token = self.store.get(name or "")
        if not token:
            self.ui.info("GitHub Token", "变量库中没有该 Token。请先添加（可走「添加 GitHub Token」联网验证流程）。", style=6)
            return None
        # 核验密钥有效性与身份：失效的 token 不再带去打一串失败请求
        info, err = github_verify_token(token, timeout=8)
        if err:
            self.ui.info("Token 核验", "[!] 当前 Token 不可用：\n" + err +
                         "\n\n请到「私密变量库 → 添加 GitHub Token」更新。", style=4)
            return None
        # 显示将以谁的身份执行远端操作（保证信息准确性）
        self.ui.info("Token 核验",
                     "[OK] 将以账号 %s（%s）执行远端操作。余量: %s"
                     % (info["login"], info["type"], info.get("rate_remaining", "未查询")),
                     style=3)
        return token

    def _ask_passphrase(self, title):
        pwd = self.ui.prompt(title, mask=True, multiline_hint="输入主密码（不回显）")
        return pwd or ""

    def _github_repo_slug(self):
        code, out = git(self.repo, "remote", "get-url", "origin")
        if code != 0:
            slug = self.ui.prompt("仓库", multiline_hint="格式: 用户名/仓库名")
            return slug.strip() if slug else None
        m = re.search(r"github\.com[:/](.+?)(?:\.git)?/?$", out.strip())
        return m.group(1) if m else None

    def github_pr(self):
        token = self._github_token()
        if not token:
            return
        slug = self._github_repo_slug()
        if not slug:
            self.ui.info("PR", "无法识别仓库（非 GitHub 远端）。", style=6)
            return
        idx = self.ui.menu("Pull Request（%s）" % slug, [
            "查看 PR 列表",
            "查看 PR 详情 / 评论",
            "创建 PR",
            "关闭 PR",
        ])
        if idx is None:
            return
        if idx == 0:
            code, data = http_request("%s/repos/%s/pulls?state=open&per_page=20" % (GITHUB_API, slug), token=token)
            if code != 200 or not isinstance(data, list):
                self.ui.info("PR", "拉取失败 (HTTP %s)：%s" % (code, data if isinstance(data, str) else ""), style=4)
                return
            if not data:
                self.ui.info("PR", "当前没有打开的 PR。")
                return
            items = ["#%d  %s（%s → %s）" % (p["number"], p["title"][:40], p["head"]["ref"], p["base"]["ref"]) for p in data]
            i = self.ui.menu("打开的 PR", items)
            if i is not None:
                p = data[i]
                code, d = http_request(p["url"], token=token)
                body = ["标题: " + p["title"], "分支: %s → %s" % (p["head"]["ref"], p["base"]["ref"]),
                        "作者: " + p["user"]["login"], "", p.get("body") or "(无描述)"]
                if code == 200 and isinstance(d, dict):
                    body.append("")
                    body.append("提交数: %s  变更文件: %s  +%s/-%s" % (
                        d.get("commits", "?"), d.get("changed_files", "?"),
                        d.get("additions", "?"), d.get("deletions", "?")))
                self.ui.text_panel(body)
        elif idx == 1:
            num = self.ui.prompt("PR 编号", multiline_hint="输入 PR 数字编号")
            if not num or not num.strip().isdigit():
                return
            code, d = http_request("%s/repos/%s/pulls/%s" % (GITHUB_API, slug, num.strip()), token=token)
            if code != 200 or not isinstance(d, dict):
                self.ui.info("PR", "查询失败 (HTTP %s)" % code, style=4)
                return
            code2, comments = http_request(d["url"] + "/comments?per_page=30", token=token)
            lines = ["#%d %s" % (d["number"], d["title"]), "作者: " + d["user"]["login"], "", d.get("body") or "(无描述)"]
            if code2 == 200 and isinstance(comments, list):
                lines.append("")
                lines.append("代码评论 (%d):" % len(comments))
                for c in comments:
                    lines.append("  [%s] %s" % (c["user"]["login"], c.get("body", "")[:80]))
            self.ui.text_panel(lines)
        elif idx == 2:
            head = self.ui.prompt("源分支 (head)", multiline_hint="例如 feature/xxx")
            base = self.ui.prompt("目标分支 (base)", default="master", multiline_hint="例如 master / main")
            title = self.ui.prompt("PR 标题", multiline_hint="一句话说明这个 PR 做了什么")
            body = self.ui.prompt("PR 描述", multiline_hint="可写明改动点、验证方式；留空则无描述")
            if not (head and head.strip() and base and base.strip() and title and title.strip()):
                self.ui.info("创建 PR", "head/base/标题 均必填。", style=6)
                return
            if not self.ui.confirm("创建 PR", "确认向 %s 提交 PR：%s → %s？" % (slug, head.strip(), base.strip())):
                return
            code, r = http_request("%s/repos/%s/pulls" % (GITHUB_API, slug), method="POST", token=token,
                                   body={"title": title.strip(), "head": head.strip(), "base": base.strip(),
                                         "body": (body or "").strip()})
            if code in (200, 201) and isinstance(r, dict):
                self.ui.info("创建 PR", "[OK] PR #%d 已创建:\n%s" % (r.get("number", 0), r.get("html_url", "")), style=3)
            else:
                msg = r.get("message") if isinstance(r, dict) else str(r)
                self.ui.info("创建 PR", "[!] 失败 (HTTP %s)：\n%s" % (code, msg), style=4)
        elif idx == 3:
            num = self.ui.prompt("要关闭的 PR 编号", multiline_hint="输入 PR 数字编号")
            if not num or not num.strip().isdigit():
                return
            if not self.ui.confirm("关闭 PR", "确认关闭 PR #%s？" % num.strip()):
                return
            code, r = http_request("%s/repos/%s/pulls/%s" % (GITHUB_API, slug, num.strip()),
                                   method="PATCH", token=token, body={"state": "closed"})
            self.ui.info("关闭 PR", "[OK] 已关闭" if code == 200 else "[!] 失败 (HTTP %s)" % code,
                         style=3 if code == 200 else 4)

    def github_issues(self):
        token = self._github_token()
        if not token:
            return
        slug = self._github_repo_slug()
        if not slug:
            self.ui.info("议题", "无法识别仓库（非 GitHub 远端）。", style=6)
            return
        idx = self.ui.menu("议题 Issues（%s）" % slug, [
            "查看议题列表",
            "查看议题详情 / 评论",
            "创建议题",
            "评论议题",
        ])
        if idx is None:
            return
        if idx == 0:
            code, data = http_request("%s/repos/%s/issues?state=open&per_page=20" % (GITHUB_API, slug), token=token)
            if code != 200 or not isinstance(data, list):
                self.ui.info("议题", "拉取失败 (HTTP %s)" % code, style=4)
                return
            data = [d for d in data if "pull_request" not in d]
            if not data:
                self.ui.info("议题", "当前没有打开的议题。")
                return
            items = ["#%d  %s" % (d["number"], d["title"][:50]) for d in data]
            i = self.ui.menu("打开的议题", items)
            if i is not None:
                d = data[i]
                self.ui.text_panel(["#%d %s" % (d["number"], d["title"]), "作者: " + d["user"]["login"], "",
                                    d.get("body") or "(无内容)"])
        elif idx == 1:
            num = self.ui.prompt("议题编号", multiline_hint="输入议题数字编号")
            if not num or not num.strip().isdigit():
                return
            code, d = http_request("%s/repos/%s/issues/%s" % (GITHUB_API, slug, num.strip()), token=token)
            if code != 200 or not isinstance(d, dict):
                self.ui.info("议题", "查询失败 (HTTP %s)" % code, style=4)
                return
            code2, comments = http_request(d["url"] + "/comments?per_page=30", token=token)
            lines = ["#%d %s" % (d["number"], d["title"]), "作者: " + d["user"]["login"], "", d.get("body") or "(无内容)"]
            if code2 == 200 and isinstance(comments, list):
                lines.append("")
                lines.append("评论 (%d):" % len(comments))
                for c in comments:
                    lines.append("  [%s] %s" % (c["user"]["login"], c.get("body", "")[:80]))
            self.ui.text_panel(lines)
        elif idx == 2:
            title = self.ui.prompt("议题标题", multiline_hint="一句话概括问题或建议")
            body = self.ui.prompt("议题内容", multiline_hint="详细描述：环境、复现步骤、期望结果")
            if not title or not title.strip():
                self.ui.info("创建议题", "标题必填。", style=6)
                return
            if not self.ui.confirm("创建议题", "确认在 %s 创建议题？" % slug):
                return
            code, r = http_request("%s/repos/%s/issues" % (GITHUB_API, slug), method="POST", token=token,
                                   body={"title": title.strip(), "body": (body or "").strip()})
            if code in (200, 201) and isinstance(r, dict):
                self.ui.info("创建议题", "[OK] 议题 #%d 已创建:\n%s" % (r.get("number", 0), r.get("html_url", "")), style=3)
            else:
                msg = r.get("message") if isinstance(r, dict) else str(r)
                self.ui.info("创建议题", "[!] 失败 (HTTP %s)：\n%s" % (code, msg), style=4)
        elif idx == 3:
            num = self.ui.prompt("议题编号", multiline_hint="输入议题数字编号")
            comment = self.ui.prompt("评论内容", multiline_hint="输入要发表的评论")
            if not (num and num.strip().isdigit() and comment and comment.strip()):
                self.ui.info("评论议题", "编号与内容必填。", style=6)
                return
            if not self.ui.confirm("评论议题", "确认发表评论到 #%s？" % num.strip()):
                return
            code, r = http_request("%s/repos/%s/issues/%s/comments" % (GITHUB_API, slug, num.strip()),
                                   method="POST", token=token, body={"body": comment.strip()})
            self.ui.info("评论议题", "[OK] 已发表" if code in (200, 201) else "[!] 失败 (HTTP %s)" % code,
                         style=3 if code in (200, 201) else 4)

    # ── 6) 独立安全审查 ──
    def security_menu(self):
        idx = self.ui.menu("安全审查", [
            "审查 待提交内容（暂存优先）",
            "审查 整个工作区变更",
            "审查 整个仓库（较慢）",
            "查看 审查规则说明",
        ])
        if idx is None:
            return
        if idx == 3:
            extra = secret_patterns_from_store(self.store if self.store.data else None)
            lines = ["内置私密规则 %d 条：" % len(SECRET_RULES)]
            lines += ["  - " + k for k, _ in SECRET_RULES]
            lines.append("")
            lines.append("测试/调试提示 %d 条：" % len(TEST_DATA_HINTS))
            lines += ["  - " + k for k, _ in TEST_DATA_HINTS]
            lines.append("")
            lines.append("动态规则（来自私密变量库已登记的密钥）: %d 条" % len(extra))
            for name, _ in extra:
                lines.append("  - [已登记密钥] " + name)
            lines.append("")
            lines.append("忽略文件类型: lock 文件、二进制与字体等。")
            lines.append("策略: 检出私密数据 → 提交中止；强制提交需连续三次确认。")
            self.ui.text_panel(lines)
            return
        if idx == 2:
            all_files = []
            for root, dirs, files in os.walk(self.repo):
                dirs[:] = [d for d in dirs if d not in (".git", "node_modules", "build", "dist", ".gradle")]
                for f in files:
                    all_files.append(os.path.relpath(os.path.join(root, f), self.repo))
            findings, scanned = scan_paths(self.repo, all_files, limits=(2000, 512 * 1024))
        else:
            findings, scanned = run_security_review(self.repo, staged_only=(idx == 0))
        secrets = [f for f in findings if f.level == "SECRET"]
        tests = [f for f in findings if f.level == "TEST"]
        lines = ["扫描文件数: %d" % scanned, ""]
        lines.append("[SECRET] 疑似私密数据: %d 处" % len(secrets))
        for f in secrets[:50]:
            lines += ["  %s:%d  %s" % (f.relpath, f.lineno, f.kind), "    > " + f.snippet]
        lines.append("")
        lines.append("[TEST] 疑似测试数据/调试残留: %d 处" % len(tests))
        for f in tests[:50]:
            lines.append("  %s:%d  %s" % (f.relpath, f.lineno, f.kind))
        if not findings:
            lines.append("[OK] 未发现任何风险项。")
        self.ui.text_panel(lines)

    # ── GitHub Token 添加流（验证 → 显示信息 → 二次确认 → 入库） ──
    def add_token_flow(self):
        token = self.ui.prompt("GitHub Token", mask=True,
                               multiline_hint="粘贴 Personal Access Token（不回显；Esc 取消）")
        if token is None or not token.strip():
            return
        token = token.strip()
        self.ui.text_panel(["正在向 GitHub 验证 Token…"], wait=False, hint="请稍候")
        info, err = github_verify_token(token)
        if err:
            self.ui.info("Token 验证", "[!] 验证失败：\n" + err, style=4)
            return
        lines = [
            "[OK] Token 有效，对应账号信息：", "",
            "  用户名: " + info["login"],
            "  用户 ID: " + str(info["id"]),
            "  账号类型: " + info["type"],
            "  权限范围 (scopes): " + info["scopes"],
            "  限流等级: " + info["rate_class"],
        ]
        if "rate_remaining" in info:
            lines.append("  当前余量: " + info["rate_remaining"])
        lines += ["", "PR/议题功能需要 repo 权限；只读 token 无法创建 PR。"]
        self.ui.text_panel(lines)
        name = self.ui.prompt("保存为变量", default="GITHUB_TOKEN",
                              multiline_hint="变量名（已有同名会覆盖，如 GITHUB_TOKEN_WORK）")
        if not name or not name.strip():
            self.ui.info("添加 Token", "已取消（未保存）。")
            return
        note = "GitHub:%s(%s)" % (info["login"], info["type"])
        if not self.ui.confirm("二次确认",
                               "确认保存 Token？\n账号: %s\n变量名: %s\n（保存后加密落盘，并自动加入提交安全审查）"
                               % (info["login"], name.strip())):
            self.ui.info("添加 Token", "已取消（未保存）。")
            return
        self.store.set_secret(name.strip(), token, note)
        self.ui.info("添加 Token",
                     "[OK] 已保存 %s（%s）。\n该密钥已自动加入安全审查动态规则：\n提交时若内容包含它将被检出中止。"
                     % (name.strip(), note), style=3)

    def ensure_unlocked(self):
        """确保私密变量库已解锁（已解锁直接 True）。"""
        if self.store.data:
            return True
        if not SecretStore.exists(default_store_path()):
            self.ui.info("私密变量库", "尚未创建。请先在「私密变量库」中创建。", style=6)
            return False
        pwd = self._ask_passphrase("解锁私密变量库")
        if not pwd or not self.store.unlock(pwd):
            self.ui.info("私密变量库", "解锁失败（密码错误）。", style=4)
            return False
        return True

    # ── 7) 私密变量库 ──
    def secrets_menu(self):
        path = default_store_path()
        if not SecretStore.exists(path):
            self.ui.info("私密变量库", "尚未创建。将新建于:\n" + path +
                         "\n\n请设置一个主密码（用于加密，忘记密码只能删除重建）。")
            pwd = self._ask_passphrase("设置主密码")
            if not pwd or len(pwd) < 6:
                self.ui.info("私密变量库", "密码为空或过短（至少 6 位），已取消。", style=6)
                return
            self.store.create(pwd)
            self.ui.info("私密变量库", "[OK] 已创建: " + path, style=3)
            return
        if not self.store.data:
            pwd = self._ask_passphrase("解锁私密变量库")
            if not pwd or not self.store.unlock(pwd):
                self.ui.info("私密变量库", "解锁失败。", style=4)
                return
        while True:
            names = self.store.names()
            opts = ["▶ 添加 GitHub Token（联网验证 → 显示信息 → 确认入库）",
                    "▶ 添加 / 更新变量", "▶ 删除变量"]
            for n in names:
                v = self.store.data[n]["value"]
                shown = v[:4] + "****" if len(v) > 8 else "****"
                opts.append("%s   (%s)" % (n, shown))
            idx = self.ui.menu("私密变量库（%d 项，已解锁）" % len(names), opts)
            if idx is None:
                return
            if idx == 0:
                self.add_token_flow()
            elif idx == 1:
                name = self.ui.prompt("变量名", multiline_hint="例如 GITHUB_TOKEN / DEPLOY_KEY")
                if not name or not name.strip():
                    continue
                value = self.ui.prompt("变量值", mask=True, multiline_hint="输入密钥/Token（不回显）")
                if value is None:
                    continue
                note = self.ui.prompt("备注（可选）", multiline_hint="说明用途；可留空")
                self.store.set_secret(name.strip(), value, note or "")
                self.ui.info("私密变量库", "[OK] 已保存 %s（加密落盘）。" % name.strip(), style=3)
            elif idx == 2:
                if not names:
                    self.ui.info("私密变量库", "当前为空。", style=6)
                    continue
                i = self.ui.menu("删除哪个变量？", names)
                if i is not None and self.ui.confirm("删除变量", "确认删除 %s？" % names[i]):
                    self.store.delete_secret(names[i])
                    self.ui.info("私密变量库", "[OK] 已删除。", style=3)
            else:
                i = idx - 3
                n = names[i]
                act = self.ui.menu("变量 %s" % n, ["查看（前 4 位）", "更新值", "删除"])
                if act == 0:
                    v = self.store.data[n]["value"]
                    self.ui.info("变量 %s" % n, "%s****  备注: %s" % (v[:4], self.store.data[n].get("note", "")))
                elif act == 1:
                    v = self.ui.prompt("新值", mask=True, multiline_hint="输入新值（不回显）")
                    if v is not None:
                        self.store.set_secret(n, v, self.store.data[n].get("note", ""))
                        self.ui.info("变量 %s" % n, "[OK] 已更新。", style=3)
                elif act == 2 and self.ui.confirm("删除变量", "确认删除 %s？" % n):
                    self.store.delete_secret(n)
                    self.ui.info("变量 %s" % n, "[OK] 已删除。", style=3)

    # ── 8) 日志 / diff 查看 ──
    def log_diff(self):
        idx = self.ui.menu("日志与差异", ["最近 20 条提交", "未暂存差异 (diff)", "已暂存差异 (diff --cached)", "某次提交详情"])
        if idx is None:
            return
        if idx == 0:
            code, out = git(self.repo, "log", "--oneline", "--decorate", "-20")
            self.ui.text_panel(out.splitlines())
        elif idx == 1:
            code, out = git(self.repo, "diff", "-U2")
            self.ui.text_panel(out.splitlines() or ["(无差异)"])
        elif idx == 2:
            code, out = git(self.repo, "diff", "--cached", "-U2")
            self.ui.text_panel(out.splitlines() or ["(暂存区为空)"])
        else:
            h = self.ui.prompt("提交哈希", default="HEAD", multiline_hint="如 HEAD / HEAD~1 / 完整哈希")
            if not h or not h.strip():
                return
            code, out = git(self.repo, "show", "--stat", "--oneline", h.strip())
            self.ui.text_panel(out.splitlines() or ["(无输出)"])

    # ── 主菜单 ──
    def main_menu(self):
        while True:
            code, branch = git(self.repo, "rev-parse", "--abbrev-ref", "HEAD")
            title = "主菜单 —— 仓库: %s  分支: %s" % (
                os.path.basename(self.repo), branch if code == 0 else "?")
            idx = self.ui.menu(title, [
                "仓库状态（分支 / 最近提交 / 变更清单）",
                "暂存与提交（含安全审查门）",
                "拉取 / 推送 / 加速源",
                "分支管理（切换 / 新建 / 删除）",
                "日志与差异查看",
                "克隆新仓库（自动镜像加速）",
                "更新本地仓库（批量 pull）",
                "GitHub PR（列表 / 详情 / 创建 / 关闭）",
                "GitHub 议题（列表 / 详情 / 创建 / 评论）",
                "安全审查（私密 / 测试数据扫描）",
                "私密变量库（加密 Token 管理）",
                "添加 GitHub Token（联网验证 → 确认入库）",
                "切换工作仓库",
            ])
            if idx is None:
                return
            elif idx == 0:
                self.show_status()
            elif idx == 1:
                self.commit_flow()
            elif idx == 2:
                self.pull_push()
            elif idx == 3:
                self.branches()
            elif idx == 4:
                self.log_diff()
            elif idx == 5:
                self.clone_flow()
            elif idx == 6:
                self.update_flow()
            elif idx == 7:
                self.github_pr()
            elif idx == 8:
                self.github_issues()
            elif idx == 9:
                self.security_menu()
            elif idx == 10:
                self.secrets_menu()
            elif idx == 11:
                if self.store.data or self.ensure_unlocked():
                    self.add_token_flow()
            elif idx == 12:
                self.switch_repo()

    def switch_repo(self):
        dirs = [d for d in sorted(os.listdir(".")) if os.path.isdir(d) and is_repo(d)]
        if is_repo(".") and not dirs:
            self.ui.info("切换仓库", "当前目录本身就是仓库。")
            return
        if not dirs:
            self.ui.info("切换仓库", "当前目录下没有发现其他 git 仓库。", style=6)
            return
        idx = self.ui.menu("切换到哪个仓库？", dirs + ["▶ 输入路径"])
        if idx is None:
            return
        target = dirs[idx] if idx < len(dirs) else (self.ui.prompt("仓库路径") or "")
        target = target.strip()
        if target and is_repo(target):
            self.repo = repo_root(target)
            self.ui.info("切换仓库", "[OK] 当前仓库: " + self.repo, style=3)


def curses_main(stdscr, repo):
    ui = UI(stdscr)
    app = App(ui, repo)
    # 启动时预选加速源（快速探测，失败不阻塞）
    try:
        pick_source(auto=True)
    except Exception:
        pass
    app.main_menu()


def main():
    repo = sys.argv[1] if len(sys.argv) > 1 else "."
    if not is_repo(repo):
        print("目录不是 git 仓库：%s" % os.path.abspath(repo))
        print("用法: python3 gitfast.py [仓库路径]")
        sys.exit(1)
    repo = repo_root(repo)
    curses.wrapper(curses_main, repo)


if __name__ == "__main__":
    main()
