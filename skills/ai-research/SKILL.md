---
name: ai-research
title: AI 联网研究与免费资源速查
description: 通用研究方法论：搜索关键词技巧、无需 API key 的公共接口清单、GitHub 镜像加速、MCP 生态、信息校验原则。不懂就查，查完必验。
aliases: [联网搜索, 免费API, MCP, 镜像]
---

# AI 联网研究与免费资源速查

## 方法论：不懂就问，问完必验

1. **先搜官方**：技术问题优先官方文档（域名 /docs、/wiki、autogen 页），再社区；
2. **关键词技巧**：中文问题搜中文（本地政策/产品），技术问题搜英文；
   报错原文原样贴进引号搜；产品名/专有名词保持原文；
3. **多轮收敛**：一次搜不到就换关键词再搜，不要在第一次结果上硬答；
4. **结果不等于新鲜**：搜索结果顺序不代表时效，看 URL/日期/正文再下结论；
   时效性数据（价格/版本/新闻）绝不凭记忆答；
5. **交叉验证**：两个独立来源一致才采信；冲突就再搜或抓原页面；
6. **写下出处**：回答里标注来源，方便人工复核。

## 无需 API Key 的公共接口（2026 实测可用）

| 接口 | 地址示例 | 用途 |
|---|---|---|
| Open-Meteo 天气 | api.open-meteo.com/v1/forecast?latitude=39.9&longitude=116.4&current_weather=true | 全球天气/预报/历史，无 key 无限制 |
| wttr.in | curl wttr.in/Beijing | 终端直接用的人类可读天气 |
| CoinGecko | api.coingecko.com/api/v3/simple/price?ids=bitcoin&vs_currencies=cny | 加密货币价格（免费档有限流） |
| GitHub API | api.github.com/repos/{owner}/{repo} | 仓库/PR/Issue，匿名 60 次/小时，带 token 5000 |
| Wikipedia REST | zh.wikipedia.org/api/rest_v1/page/summary/{词条} | 百科摘要 |
| IP 归属 | ip-api.com/json/{ip}（http 免费档） | IP 地理位置粗查 |
| 汇率 | open.er-api.com/v6/latest/USD | 欧洲央行系汇率（open 端点免 key） |
| 节日/工作日 | timor.tech/api/holiday/info/{日期} | 中国节假日判断 |
| Bilibili 状态 | api.bilibili.com/x/web-interface/retention/... 等 | 部分公开端点（注意 UA 与风控） |

使用原则：免费档随时可能限流/改版，调失败先怀疑对方变了，重读官方文档；
UA 必带（很多接口拒绝默认 UA）；结果缓存，别高频打。

## GitHub 镜像加速（国内网络必备）

前缀镜像：`镜像前缀 + 完整 GitHub URL`，clone/release/raw/archive 全支持，不支持 SSH。

```
https://gh-proxy.com/      https://ghfast.top/
https://ghproxy.net/       https://mirror.ghproxy.com/
https://gh.llkk.cc/        https://hub.gitmirror.com/
```

- 用法：`git clone https://gh-proxy.com/https://github.com/作者/仓库`
- 自动选择：先探测 github.com 直连（超时 3s），失败/慢则并发探测各镜像取最快；
- 镜像是第三方公益服务，随时可能失效/限速，失败换下一个，重要产物校验哈希；
- Release 大文件：`https://gh-proxy.com/https://github.com/.../releases/download/...`。
- 其它常用源：pip 走 mirrors.tencent.com / aliyun；npm 走 npmmirror.com；
  Maven/Gradle 走 aliyun maven；Docker 镜像见各云厂商加速器。

## MCP（Model Context Protocol）

- 定位：给 AI 接工具的标准协议（官方与社区 server 生态，如 filesystem/git/fetch/browser）；
- 选取原则：优先官方维护的 server；社区 server 看星标+最近提交+权限面；
- 无需 key 的起步组合：`filesystem`（本地文件）+ `git`（仓库操作）+ `fetch`（网页抓取）；
- 写自己的 MCP server：stdio JSON-RPC，工具=名字+JSON Schema+执行函数；
  项目里已有自研 JS 解释器先例（QQ 机器人面板的模块系统），同思路可复用。

## 把"搜索"用成能力而不是动作

- **搜实时**：任何带"最新/现在/价格/版本"的问题必须搜，先看变更记录/changelog 页；
- **搜踩坑**：报错原文 + 框架名 + "issue" 往往直中 GitHub issue；
- **搜规则**：平台类限制（频控/额度）只信官方文档当前版本，旧博客会过期；
- **记录沉淀**：查到的稳定结论写进项目 skill/知识库，下次免搜；
  时效性结论只写"截至某日"，下次再验。

## 安全与隐私红线

- 搜索与调用公共 API 时**不带任何私密数据**（token/群号/玩家名/密钥）；
- token 只进本地私密变量库（见 tools/gitfast），不进代码、不进日志、不进搜索词；
- 抓取的页面内容落库前过一遍泄密扫描（仓库 tools/pre-commit-security-gate.js 同款思路）。
