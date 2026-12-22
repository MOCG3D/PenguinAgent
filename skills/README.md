# Skills —— HuHoBot AI 技能库

面向 AI 助手（agent）的可装载技能集：每个目录一个 SKILL.md（含 name/description 元信息），
AI 在接到相关任务前装载对应 skill，即获得该领域的完整上下文与操作指引。
也支持直接给人阅读——每篇都是可独立使用的中文手册。

## 安装与使用

```bash
# 单独下载一个 skill（镜像加速可用任意前缀，如 https://gh-proxy.com/）
curl -LO https://raw.githubusercontent.com/<org>/<repo>/master/skills/huhobot-qq-api/SKILL.md

# AI 侧装载约定：读取 SKILL.md → 按 frontmatter 的 name/description 判断适用性 → 按正文执行
```

SKILL.md frontmatter 规范：

```markdown
---
name: 技能标识（小写连字符）
title: 展示名
description: 一句话说明覆盖范围与使用时机（AI 靠它决定是否装载）
aliases: [别名]
---
```

### 在 skill 里存图像

无需外链：把小图转成 base64 data URL 直接写进 Markdown 即可自包含——

```markdown
![界面示意](data:image/png;base64,iVBORw0KGgoAAAANSUhEUg...)
```

大图（>100KB）不建议内嵌，放 `docs/screenshots/` 用相对链接引用。

## 技能清单

| Skill | 适用任务 | 内容要点 |
|---|---|---|
| [huhobot-overview](huhobot-overview/SKILL.md) | 改代码/加功能/找文件 | 模块地图、数据流、指令/AI 工具/配置项三大扩展点、踩坑清单 |
| [huhobot-qq-api](huhobot-qq-api/SKILL.md) | 任何 QQ 收发相关开发 | 官方 api-v2 全部硬性限制：频控额度/被动主动/撤回/错误码/事件，2026-12 校准 |
| [huhobot-dev](huhobot-dev/SKILL.md) | 编译/测试/提交 | JDK21 命令、qq-mock 链路测试、安全门流程、高频踩坑速查表 |
| [huhobot-webui](huhobot-webui/SKILL.md) | WebUI/配置项/风格 | **冰蓝控制台设计 token**（考古自 v1.21→v1.22 重构）、schema 单点驱动、新增配置项四步示例 |
| [huhobot-addon](huhobot-addon/SKILL.md) | 编写 addons 脚本扩展 | 目录结构、**Bird API 全表（100+ 方法）**、JS/Lua/Java/Python 兼容层、安装分发、实战范式 |
| [general-terminal-tui](general-terminal-tui/SKILL.md) | 任何终端工具开发（通用） | curses 四原语框架、颜色语义、危险操作分层确认、sleep 漂移规避等可测试性经验 |
| [ai-research](ai-research/SKILL.md) | 联网研究/查资料 | 搜索方法论、**深度思考法（假设驱动/置信度三档/证据链）**、免 key API 清单、镜像、MCP |

## 维护约定

- 内容以"稳定结论 + 截至日期"为准：平台规则类（QQ API）每次官方变更后更新对应条目；
- 新增 skill 复制 frontmatter 模板，正文用中文，写"怎么做"而不是"是什么"；
- 敏感信息零容忍：任何 skill 不得包含真实 token、群号、玩家数据。
