#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
工作区快照工具 —— 把指定目录的全部文件导出为一份完美排版的 JSONL，
之后可直接查询其中的全部代码与数据，做全面体检。

用法:
    python3 snapshot.py build  <目录> [-o 输出.jsonl]     # 生成快照
    python3 snapshot.py query <快照.jsonl> <子命令> [...]  # 查询快照

查询子命令:
    stats                          # 总览: 文件数/总行数/语言分布/最大文件
    find <关键词> [--ext py,java]  # 内容包含关键词(显示命中行)
    grep <正则> [--ext ...]        # 内容正则
    path <模式>                    # 路径 glob 匹配(如 */messaging/*.java)
    scan [--full]                  # 问题扫描: 私密数据/测试残留/吞错/TODO 等
    file <路径>                    # 打印单个文件全文(带行号)

JSONL 每行一个对象, 字段固定顺序:
    path, size, lines, ext, lang, sha256, content(文本文件全文) / binary(二进制标记)
排除: .git, build, target, node_modules, __pycache__, dist, .gradle, out, deps(可用 --include-deps 打开)
"""

import argparse
import hashlib
import json
import os
import re
import sys

EXCLUDE_DIRS = {".git", "build", "target", "node_modules", "__pycache__",
                "dist", ".gradle", "out", "run", "libs", "bin"}
BINARY_EXTS = {".png", ".jpg", ".jpeg", ".gif", ".ico", ".webp", ".woff", ".woff2",
               ".ttf", ".otf", ".jar", ".class", ".so", ".zip", ".gz", ".pdf",
               ".exe", ".dll", ".dylib", ".bin", ".dat", ".mp3", ".mp4"}
MAX_TEXT_BYTES = 2 * 1024 * 1024  # 单文本文件最多收录 2MB

LANG_BY_EXT = {
    ".java": "Java", ".kt": "Kotlin", ".py": "Python", ".js": "JavaScript",
    ".lua": "Lua", ".c": "C", ".cpp": "C++", ".h": "C/C++头", ".rs": "Rust",
    ".cs": "C#", ".sh": "Shell", ".md": "Markdown", ".yml": "YAML",
    ".yaml": "YAML", ".json": "JSON", ".xml": "XML", ".html": "HTML",
    ".css": "CSS", ".toml": "TOML", ".properties": "Properties",
    ".gradle": "Gradle", ".kts": "Gradle-KTS", ".sql": "SQL", ".txt": "文本",
}

# ─────────────────────────── build ───────────────────────────

def iter_files(root, include_deps=False):
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames
                       if d not in EXCLUDE_DIRS
                       and not (d == "deps" and not include_deps)]
        for fn in filenames:
            yield os.path.join(dirpath, fn)


def build(root, out_path, include_deps=False):
    root = os.path.abspath(root)
    records, skipped = 0, []
    with open(out_path, "w", encoding="utf-8") as out:
        for path in iter_files(root, include_deps):
            rel = os.path.relpath(path, root)
            ext = os.path.splitext(path)[1].lower()
            size = os.path.getsize(path)
            base = {"path": rel.replace(os.sep, "/"), "size": size,
                    "ext": ext, "lang": LANG_BY_EXT.get(ext, "其它")}
            if ext in BINARY_EXTS:
                base["binary"] = True
                base["content"] = ""
                base["lines"] = 0
                skipped.append(rel)
            elif size > MAX_TEXT_BYTES:
                base["binary"] = False
                base["content"] = ""
                base["lines"] = 0
                base["truncated"] = True
                skipped.append(rel + " (超2MB只记元数据)")
            else:
                try:
                    text = open(path, "r", encoding="utf-8", errors="replace").read()
                except OSError as e:
                    base["binary"] = True
                    base["content"] = ""
                    base["lines"] = 0
                    base["error"] = str(e)
                    skipped.append(rel + " (读取失败)")
                    continue
                base["binary"] = False
                base["content"] = text
                base["lines"] = text.count("\n") + (0 if text.endswith("\n") or not text else 1)
            base["sha256"] = hashlib.sha256(
                (base["content"] or str(size)).encode("utf-8", "replace")).hexdigest()[:16]
            # 完美排版：ensure_ascii=False（中文原样）、无多余空白、字段顺序固定
            out.write(json.dumps(base, ensure_ascii=False, sort_keys=False) + "\n")
            records += 1
    size = os.path.getsize(out_path)
    print("快照完成: %d 个文件 → %s (%.1f MB)" % (records, out_path, size / 1048576))
    if skipped:
        print("收录受限 %d 个（二进制/超大文件，只记元数据）:" % len(skipped))
        for s in skipped[:10]:
            print("  - " + s)
        if len(skipped) > 10:
            print("  ... 等共 %d 个" % len(skipped))


# ─────────────────────────── query ───────────────────────────

def load(path):
    recs = []
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                recs.append(json.loads(line))
    return recs


def ext_filter(args):
    if not args.ext:
        return lambda r: True
    allow = {e if e.startswith(".") else "." + e for e in args.ext.split(",")}
    return lambda r: r["ext"] in allow


def cmd_stats(recs, args):
    total_lines = sum(r["lines"] for r in recs)
    langs = {}
    for r in recs:
        langs[r["lang"]] = langs.get(r["lang"], 0) + r["lines"]
    print("文件总数: %d（文本 %d / 二进制 %d）" % (
        len(recs), sum(1 for r in recs if not r.get("binary")), sum(1 for r in recs if r.get("binary"))))
    print("代码与文本总行数: %d" % total_lines)
    print("语言分布（按行数 Top 12）:")
    for lang, n in sorted(langs.items(), key=lambda kv: -kv[1])[:12]:
        print("  %-12s %7d 行" % (lang, n))
    biggest = sorted(recs, key=lambda r: -r["size"])[:5]
    print("最大文件 Top5:")
    for r in biggest:
        print("  %6.1fKB  %s" % (r["size"] / 1024, r["path"]))


def cmd_find(recs, args):
    kw = args.pattern.lower()
    f = ext_filter(args)
    hits = 0
    for r in recs:
        if not f(r) or r.get("binary"):
            continue
        for i, line in enumerate(r["content"].splitlines(), 1):
            if kw in line.lower():
                hits += 1
                if hits <= args.limit:
                    print("%s:%d: %s" % (r["path"], i, line.strip()[:160]))
    print("[find] '%s' 共命中 %d 行" % (args.pattern, hits))


def cmd_grep(recs, args):
    pat = re.compile(args.pattern)
    f = ext_filter(args)
    hits = 0
    for r in recs:
        if not f(r) or r.get("binary"):
            continue
        for i, line in enumerate(r["content"].splitlines(), 1):
            if pat.search(line):
                hits += 1
                if hits <= args.limit:
                    print("%s:%d: %s" % (r["path"], i, line.strip()[:160]))
    print("[grep] 共命中 %d 行" % hits)


def cmd_path(recs, args):
    pat = re.compile(args.pattern)
    for r in recs:
        if pat.search(r["path"]):
            print("%-60s %8d B  %5d 行  %s" % (r["path"], r["size"], r["lines"], r["lang"]))


def cmd_file(recs, args):
    for r in recs:
        if r["path"] == args.pattern:
            for i, line in enumerate(r["content"].splitlines(), 1):
                print("%5d  %s" % (i, line))
            return
    print("未找到: " + args.pattern)


# ─────────────────────────── scan（问题体检） ───────────────────────────

SCAN_RULES = [
    ("SECRET:GitHub Token", r"\bgh[pousr]_[A-Za-z0-9]{20,}\b"),
    ("SECRET:OpenAI风格密钥", r"\bsk-[A-Za-z0-9_-]{20,}\b"),
    ("SECRET:AWS Key", r"\bAKIA[0-9A-Z]{16}\b"),
    ("SECRET:Bearer凭证", r"(?i)bearer\s+[A-Za-z0-9_\-\.=+/]{24,}"),
    ("SECRET:密钥赋值", r"(?i)(secret|password|passwd|token|api[_-]?key)\s*[:=]\s*['\"](?![<\[])[^'\"\s]{12,}['\"]"),
    ("SECRET:私钥内容", r"-----BEGIN (RSA |EC |DSA |OPENSSH )?PRIVATE KEY-----"),
    ("SECRET:手机号", r"(?<![\da-fA-F])1[3-9]\d{9}(?![\da-fA-F])"),  # 排除长hex串（SHA256等）误报
    ("SECRET:邮箱", r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}"),
    ("TEST:TODO/FIXME", r"(?i)\b(TODO|FIXME|XXX|HACK)\b[:\s]"),
    ("TEST:占位符", r"(?i)(your[_-]?(api[_-]?key|token|password|secret)|placeholder|dummy|示例密钥|你的密钥)"),
    ("BUG:catch吞错(Throwable)", r"catch\s*\(\s*Throwable\s+\w+\s*\)\s*\{\s*\}"),
    ("BUG:Java==字符串比较", r"\b\w+\s*==\s*\"[^\"]+\""),  # 只应看 .java 文件（JS 弱等比是惯例）
    ("BUG:printStackTrace残留", r"\.printStackTrace\(\)"),
    ("BUG:System.out.println残留", r"(?i)System\.out\.println\("),
]


def cmd_scan(recs, args):
    f = ext_filter(args) if hasattr(args, "ext") else (lambda r: True)
    results = {}
    for r in recs:
        if r.get("binary") or not f(r):
            continue
        for i, line in enumerate(r["content"].splitlines(), 1):
            for kind, pat in SCAN_RULES:
                if re.search(pat, line):
                    results.setdefault(kind, []).append((r["path"], i, line.strip()[:140]))
    secret_total = 0
    for kind in sorted(results):
        hits = results[kind]
        level = "SECRET" if kind.startswith("SECRET") else ("TEST" if kind.startswith("TEST") else "BUG")
        if level == "SECRET":
            secret_total += len(hits)
        print("\n[%s] %s —— %d 处" % (level, kind, len(hits)))
        for path, lineno, snippet in hits[:args.limit]:
            print("  %s:%d  %s" % (path, lineno, snippet))
        if len(hits) > args.limit:
            print("  ... 等共 %d 处" % len(hits))
    print("\n===== 体检结论 =====")
    print("疑似私密数据: %d 处（必须清零才能公开提交）" % secret_total)
    print("测试/调试残留与疑似 BUG: %d 处（逐条人工确认）" % (len(results) and sum(
        len(v) for k, v in results.items() if not k.startswith("SECRET"))))


def main():
    ap = argparse.ArgumentParser(description="工作区快照与查询")
    sub = ap.add_subparsers(dest="cmd", required=True)

    b = sub.add_parser("build")
    b.add_argument("root")
    b.add_argument("-o", "--out", default="workspace-snapshot.jsonl")
    b.add_argument("--include-deps", action="store_true")
    b.set_defaults(fn=lambda a: build(a.root, a.out, a.include_deps))

    q = sub.add_parser("query")
    q.add_argument("snapshot")
    q.add_argument("sub", choices=["stats", "find", "grep", "path", "scan", "file"])
    q.add_argument("pattern", nargs="?", default="")
    q.add_argument("--ext", default="")
    q.add_argument("--limit", type=int, default=20)
    q.set_defaults(fn=None)

    args = ap.parse_args()
    if args.cmd == "build":
        args.fn(args)
        return
    recs = load(args.snapshot)
    {"stats": cmd_stats, "find": cmd_find, "grep": cmd_grep,
     "path": cmd_path, "scan": cmd_scan, "file": cmd_file}[args.sub](recs, args)


if __name__ == "__main__":
    main()
