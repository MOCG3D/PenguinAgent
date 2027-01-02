# ALL.md — HuHoBotPenguinAgent 超级文档

> 本文档是迄今为止最完整的全功能说明：全版本介绍、全部工具清单、全部配置项说明、
> 新手快速上手、开发者扩展全流程、全方位 FAQ。**不做精简，只求完整精准。**
> 适用版本：v2.2.0（含本仓库 feature/public-management-v2 全部更新）

---

## 目录索引

- [一、项目是什么](#一项目是什么)
- [二、全版本演进史](#二全版本演进史)
- [三、新手快速上手（5 分钟）](#三新手快速上手5-分钟)
- [四、聊天 AI 与 Agent：双 AI 体系](#四聊天-ai-与-agent双-ai-体系)
- [五、全部工具清单（含启用条件）](#五全部工具清单含启用条件)
- [六、全部 QQ 指令](#六全部-qq-指令)
- [七、配置文件全项说明（ai.yml / config.yml）](#七配置文件全项说明)
- [八、多服务端安装矩阵](#八多服务端安装矩阵)
- [九、开发者扩展开发全流程](#九开发者扩展开发全流程)
- [十、安全体系与防封机制](#十安全体系与防封机制)
- [十一、全方位 FAQ](#十一全方位-faq)

---


---

## 仓库结构（双语言，v2.2.0）

| 路径 | 语言 | 构建 |
|---|---|---|
| `common/` `server/` | **Java**（主工程） | `./gradlew build` → `*-java.jar` |
| `kotlin-edition/` | **Kotlin**（完整独立工程，功能同步） | `./gradlew -p kotlin-edition build` → `*-KT.jar` |
| `platform/Fabric/` | 适配器（Loom 矩阵 1.19.4~1.21.8） | `platform/Fabric/build-matrix.sh` |
| `platform/Forge/` | 适配器（Forge 47~58 矩阵） | `platform/Forge/build-matrix.sh` |
| `deps/qqpd-bot-java/` | QQ 官方 SDK（submodule） | 双端共享 |

两门语言是两个独立 Gradle 工程，同名类互不冲突；新功能双端同步交付。

## 一、项目是什么

HuHoBotPenguinAgent 是一个**装在 Minecraft 服务器上的 QQ 群机器人插件**：
- 走 **QQ 官方机器人 API v2**（无需第三方客户端、零封号风险）
- 群服互通：游戏聊天/进出服/死亡播报 ↔ QQ 群实时同步
- **双 AI**：聊天 AI（所有人可用的闲聊助手）+ Agent（管理员的服务器管家，可执行命令）
- 全自动图片卡片：玩家信息卡、背包图、在线日历、聊天记录图
- 语音双向：QQ 语音→ASR→AI→TTS 语音回复
- 多服务端：Paper/Fabric/Forge/Nukkit/Allay/Velocity/BungeeCord

**协议与安全**：AGPL-3.0 开源；AI 生成代码已经核验与全流程测试，但不保证无 bug，请自行斟酌并备份。

---

## 二、全版本演进史

| 版本段 | 里程碑 |
|---|---|
| v1.1 → v1.9 | 首版群服互通、白名单、签到、指令系统雏形 |
| v1.10 → v1.19 | 指令扩展、图片卡片、群务自动化、稳定性强化 |
| v1.20 → v1.24 | 多平台矩阵雏形、SQLite 存储、配置体系成型 |
| **v2.0** | 大重构：全仓库主体转 Java、15 个安装包全平台矩阵 |
| **v2.1** | WebUI 网页指挥台、手机适配 |
| **v2.2** | QQ 官方 API v2 全接线（语音/富媒体/频道）、AI 管家时代 |
| v2.2.0+（本仓库） | 语音直通、富媒体二进制直传、群上下文工具组、引用识别、必应搜索、WebUI 三级审批、使用量面板排序、安全防护三件套 |
| v2.2.0（2026-12 收尾） | 定时群管审查、自动群报、富媒体/频道/语音处理器真实现并接线、审查报告变量屏蔽、双语言（Java 主线 + kotlin-main 独立分支）、全版本 jar 矩阵 |

---

## 三、新手快速上手（5 分钟）

1. **下载**：GitHub Releases 找对应服务端的 `-java.jar`
2. **安装**：丢进 `plugins/`，重启服务器
3. **配置**：编辑 `plugins/HuHoBotPenguin/config.yml` 填 QQ 开放平台的 AppID/Secret
4. **绑定**：把机器人拉进群，群内发 `@机器人 /绑定 你的游戏ID`
5. **AI（可选）**：`ai.yml` 填 `agent.base-url/api-key/model`（任意 OpenAI 兼容接口）

> 遇到"服务器尚未绑定"提示：在群里发 `@机器人 /绑定 <屏幕上显示的码>`

---

## 四、聊天 AI 与 Agent：双 AI 体系

| 维度 | 聊天 AI | Agent |
|---|---|---|
| 谁能用 | 所有人（@机器人 即可） | 仅管理员 |
| 触发 | @机器人 + 普通聊天；**语音消息直接说也行** | `@机器人 /agent <任务>` |
| 能力 | 只读：聊天记录/语音转写/图片识别/搜索/记忆/TTS | 聊天AI 全部 + 管服务器（执行命令/群管理/定时任务） |
| 审批 | 无（只读无风险） | `agent.command-mode`：auto=一律执行 / ai=AI 风险审查 / manual=人工审批卡 |

**工具调用的可视化**：AI 每次调用的工具名/参数/返回都会记录在服务端日志（`Agent 诊断`）。

---

## 五、全部工具清单（含启用条件）

### 5.1 聊天 AI 工具（所有人会话内）

| 工具 | 功能 | 需要的配置 |
|---|---|---|
| `speak_tts` | 发语音消息（preset/natural/clone 三模式） | `tts.enabled: true` + MiMo key |
| `get_chat_history` | 翻看/搜索群聊记录（含语音/图片标记） | 无（内置） |
| `transcribe_voice` | 语音 URL → 文字（QQ 转写优先，无则走 ASR） | 最好配 `media.asr`（SenseVoice） |
| `view_image` | 图片 URL → 描述/回答（自定义提问） | 最好配 `media.ocr`（GLM-4V） |
| `web_search` | 联网搜索（provider=bing 免 key；多关键词空格分隔自动拆分） | `search.provider` 非 none |
| memory 系列 | 记忆库读写检索 | `agent.memory.enabled: true` |

### 5.2 Agent 专属工具（管理员会话内，聊天 AI 全部工具之外另有 34 个）

**服务器只读类**
| 工具 | 功能 |
|---|---|
| `get_server_status` | 服务器实时状态（TPS/内存/在线） |
| `get_online_list` | 在线玩家列表 |
| `get_player_info` | 玩家统计（击杀/死亡/等级/位置） |
| `get_player_inventory` | 玩家背包内容（文本，管理员） |
| `get_command_help` | 命令帮助 |
| `read_server_logs` | 读服务端日志（排查错误用） |
| `get_server_plugin_list` | **插件列表（默认隐藏，议题 #10；管理员可配置开启）** |
| `load_skill` | 加载命令语法 SKILL 文档 |

**服务器管理类（危险，走审批）**
| 工具 | 功能 |
|---|---|
| `run_command` | 控制台执行命令 |
| `create_timed_task` / `delete_timed_task` | 定时任务管理 |

**QQ 群管理类（危险，走审批）**
| 工具 | 功能 |
|---|---|
| `get_group_info` / `get_bot_state` | 群信息/机器人状态 |
| `get_group_announces` | 群公告列表 |
| `get_user_info` | 用户信息（昵称/头像/OpenID） |
| `at_all_members` | @全体（每日 1 次，需管理员授权） |
| `get_join_requests` / `approve_join_request` | 入群申请/审批 |
| `get_mute_status` / `set_member_mute` | 禁言状态/设置禁言 |
| `list/create/update/delete/execute_auto_approve_policy` | 入群自动审批策略全家桶 |
| `update_whitelist_users` | 策略白名单 |

**媒体类**（`media.image-gen`/`ocr` 配置后）
| 工具 | 功能 |
|---|---|
| `generate_image` | AI 画图（CogView-3-Flash） |
| `generate_video` | AI 视频（CogVideoX-Flash，限流严重时不可用） |
| `ocr_image` | 图片 OCR |

**基础工具**：`calculate`（算术）、`random_choice`（随机）、`sleep`（异步等待）

### 5.3 危险工具（人工审批卡）

`run_command`、群管理 15 件套、`create_timed_task`（MANUAL 模式）——
触发时群里发审批卡片（同意/拒绝按钮，30 秒超时自动拒）；网页指挥台走三级审批。

---

## 六、全部 QQ 指令

（@机器人 前缀；帮助面板自动同步到群）

**公共**：`帮助` `玩家信息 <名>` `我的背包` `我的末影箱` `绑定 <ID>` `解绑` `签到` `查在线` `玩家聊天` `聊天记录` `聊天记录排除 <玩家1,玩家2> [#页码]` `聊天记录高级 <正则> [#页码]`
**管理员**：`背包查看 <名>` `末影箱查看 <名>` `背包物品查询 <名> <槽位>` `末影箱物品查询` `执行 <命令>` `管理员执行` `压缩` `压缩token` `压缩保留` `聊天压缩` `添加免验证` `定时任务` `群公告` `审批` `禁言` `解禁` …
**AI**：`/agent <任务>`（管理员）

### 6.1 聊天记录筛选全语法（v2.2.0）

| 写法 | 含义 | 示例 |
|---|---|---|
| `/聊天记录 [页码]` | 全部公共聊天 | `/聊天记录 2` |
| `/玩家聊天 <名> [页码]` | 指定玩家 | `/玩家聊天 Steve 1` |
| `/聊天记录排除 <名1,名2> [#页码]` | 排除多名玩家 | `/聊天记录排除 Steve,Alex #2` |
| `/聊天记录高级 <表达式> [#页码]` | 高级筛选 | 见下表 |

**高级表达式三种模式**：

| 模式 | 写法 | 说明 |
|---|---|---|
| 正则（默认） | `交易\|出售`、`/trade/i` | Java 正则；`/re/flags` 支持 i/s/m |
| 通配符 | `通配:*交易*`、`glob:?钻石*` | `*` 任意串，`?` 单字符，其余自动转义 |
| 运算式 | `交易 && 钻石`、`交易 \|\| 出售`、`交易 && !bot` | AND / OR / NOT；项默认按通配符，`re:` 前缀写正则 |

- **变量**（各模式通用）：`{玩家}` `{数字}` `{时间}` `{任意}`（英文别名 `{player}{number}{time}{any}`）
- **忽略大小写**：任意模式前加 `i:`，如 `i:通配:*diamond*`
- **页码**：`#2` 或 `第2页` —— 显式标注，数字玩家名（如「3」）不会与页码混淆
- **安全**：表达式 ≤200 字符、匹配文本截断 400 字符（防灾难性回溯）
- 匹配目标为「玩家名: 消息」拼接文本

**模糊词**：`command-aliases.map` 支持**前缀**匹配与 `*` 通配（如 `帮*`），模糊词不出现在面板。
**自定义命令**：支持 `{params}` `{group}` `{user}` `{name}` `{nickname}` 变量，`huhobot run/adminrun` 执行，权限分组。

---

## 七、配置文件全项说明

### ai.yml（AI 相关全部）

| 节 | 关键项 | 说明 |
|---|---|---|
| `agent` | enabled/base-url/api-key/model | Agent 主模型（OpenAI 兼容） |
| | max-steps (1..100) | 每任务最大往返轮数 |
| | timeout-seconds (30..600) | 请求超时 |
| | command-mode | auto / ai / manual（三级审批） |
| | think / think-param / think-level | 原生推理开关与参数 |
| | tools | 工具白名单（空=全部） |
| | memory.enabled | 长期记忆 |
| `chat-ai` | 同上结构 | 聊天 AI（独立模型/密钥） |
| `tts` | enabled / api-key / upload-mode | 语音合成（url 或 qq-upload 二进制直传） |
| | preset-model / natural-model / clone-model | MiMo 三模型 |
| | max-per-turn | 每轮语音上限 |
| `search` | provider | none/exa/brave/jina/pmeta/zhipu/doubao/deepseek/**bing**/custom/js |
| `media.ocr` | base-url/api-key/model | 视觉识别（GLM-4V-Flash 推荐） |
| `media.asr` | 同上 | 语音识别（SenseVoiceSmall） |
| `media.image-gen` | 同上 | AI 画图（CogView-3-Flash） |
| `agent-pro.enabled` | | AI 实时编写扩展（**建议仅 WebUI 使用，QQ 群禁用**） |

### config.yml（核心）

| 节 | 关键项 |
|---|---|
| `bot` | app-id / secret / mock-gateway / groups / auto-add-groups |
| `chat-format` | from-game / from-group / start-with |
| `player-events` | join/quit/death 的 enabled+format（**支持聚合窗口**） |
| `broadcast` | aggregate-window-seconds / aggregate-max-lines（进出服消息聚合，防止刷屏） |
| `admin` | mode: both（群主/管理员自动=机器人管理员）/ openids |
| `command-aliases` | map / rename（模糊词+通配符） |
| `command-blacklist` | 禁止 AI/自定义命令执行的命令 |
| `onlinelist` | 查在线图片样式/皮肤/cooldown |

> 全部 142 配置项速查见 WebUI（127.0.0.1:5678）或 `docs/`。

---

## 八、多服务端安装矩阵

| 服务端 | 版本 | 安装包 |
|---|---|---|
| Paper/Spigot | 1.16+ | HuHoBot-Penguin-x.x.x-java.jar |
| Fabric | 1.19.4/1.20.1/1.20.4/1.21.1/1.21.4/1.21.8 | 对应专版 jar |
| Forge | 1.20.1/1.20.4/1.21.1/1.21.4/1.21.8 | 对应专版 jar |
| Nukkit/PNX | 基岩系 | HuHoBot-Penguin-Nukkit |
| Allay | 基岩新核心 | HuHoBot-Penguin-Allay |
| Velocity/BungeeCord | 代理端 | Proxy 版 |

运行时下载版（RD）：几 KB 引导器，首启自动下载完整包并校验 SHA-256。

### 8.1 版本区间实测矩阵（2026-01-02 真机验证）

| 版本区间 | 服务端软件 | Java 要求 | 验证结果 |
|---|---|---|---|
| MC 26.4 / 26.4.1 | Paper 26.4.1 build 103 | Java 25 | ✅ 已实测：插件加载 288ms，`/huhobot` 命令正常 |
| MC 1.21.x | Paper 1.21.11 build 34 | Java 21 | ✅ 已实测：完整启动+QQ wss+面板同步 |
| MC 1.18.x | Paper 1.18.2 build 388 | Java 17 | ✅ 已实测：插件加载 501ms，`/huhobot info` 正常返回 |
| MC 1.16~1.17 | Paper 同区间 | Java 16/17 | api-version 声明兼容，未逐一实测 |
| MC 1.8~1.15 | Spigot 老版本 | Java 8~16 | 需专用 legacy 构建（规划中，主 jar 不兼容） |

> 26.x 起 Minecraft 改年度版本号（26.1=2026 春，26.4=2026-12-08 正式版），
> 服务端需 Java 25；本插件在 Paper 26.4.1 上完整可用（同一 jar，无需重编译）。

### 8.2 插件兼容性实测（同服共存）

| 插件 | 结果 |
|---|---|
| PlaceholderAPI 2.12.3 | ✅ 已接入（启动日志「已接入 PlaceholderAPI」，占位符生效） |
| LuckPerms 5.5.95 | ✅ 共存无冲突 |
| ViaVersion 5.13.3 | ✅ 共存无冲突 |
| CommandAPI 12.1.0 | ✅ 共存无冲突 |
| fakeplayer 0.3.19 | ✅ 共存无冲突 |
| HuHoBot-AddonKit 1.0.0 | ✅ 同源扩展正常加载 |
| WorldEdit | ⚠️ 与本插件无关：7.4.7-beta 需 Java 25；Java 21 服请用 7.4.6 及以下 |

---

## 九、开发者扩展开发全流程

### 9.1 脚本扩展（JS/Lua，最快）
```
plugins/HuHoBotPenguin/addons/<名字>/main.js
```
Bird 全局对象 100+ 方法（发消息/事件/命令），改完 `/huhobot scripts reload` 热加载。
Agent Pro（`agent-pro.enabled: true`）下 AI 可**自己写扩展并热加载**（仅建议 WebUI 使用）。

### 9.2 Java 插件扩展（AddonKit）
Rhino 宿主桥/公共服务协议/原生语言编译桥（Rust/C/C++）/现代化查在线。
构建：`addonkit/build.sh`（JDK21 离线 javac）。

### 9.3 Skills 技能库
`skills/` 七份中文 SKILL.md（overview/qq-api/dev/webui/addon/tui/ai-research），
AI 用 `load_skill` 加载后按文档行事。

### 9.4 从零写一个示例扩展（完整代码指引）
```javascript
// plugins/HuHoBotPenguin/addons/hello/main.js
Bird.on("group_message", (e) => {
  const text = Bird.raw(e).content || "";
  if (text.includes("/hello")) {
    Bird.reply(e, "Hello from 扩展！");
  }
});
```
保存后 `/huhobot scripts reload` 即生效——无重启、无编译。

**扩展可用的 API 通道**：Bird（脚本）/ ExtensionBridge（Agent Pro）/ 公共服务协议（跨服）/ RCON / WebUI API。

### 9.5 AddonApi 稳定接口（v2.2.0 新增·Java 扩展用）

`agent.addon.AddonApi` 是面向 Java 扩展的**只增不改**门面，旧脚本扩展完全不受影响：

```java
import agent.addon.AddonApi;
import agent.chatlog.ChatLogStore;

// 能力探测（版本语义化，未来只增不改）
AddonApi.version();               // "1.0.0"
AddonApi.has("chat.listen");      // true

// 读最近公共聊天（只读快照，旧→新）
for (ChatLogStore.Entry e : AddonApi.recentChat(50)) {
    System.out.println(e.name + ": " + e.message);
}

// 订阅新公共聊天（回调在记录线程，禁止阻塞；异常自动隔离不影响主链路）
AddonApi.onChat(entry -> { /* 你的逻辑 */ });

// 发 QQ 群消息（受白名单/频控约束）
AddonApi.sendGroupMessage(groupOpenId, "Hello");

// 服务端信息
AddonApi.platformName();          // "spigot" 等
AddonApi.serverVersion();         // "1.21.11"
AddonApi.onlinePlayers();         // List<String>
AddonApi.log("扩展启动完成");     // 带 [Addon] 前缀写入宿主日志
```

能力清单：`chat.read` `chat.listen` `group.send` `server.info` `log`。


---

## 十、安全体系与防封机制

1. **红绿灯系统**：主动消息限速、按群串行、每日 1000 条计数、快满自动降级
2. **两步法发送**：先 `srv_send_msg=false` 上传拿 file_info，再 `msg_type=7` 被动发送（省主动额度）
3. **msg_id 去重**：入站 5 分钟窗口去重重复推送
4. **msg_seq 去重重试**：40054005 自动 seq+1 重发
5. **敏感词审核**：入站/出站双向 + AI 复核 + 自动撤回
6. **命令黑名单**：AI/自定义命令不可触达黑名单命令
7. **AI 自调用防护**：禁止 AI 再调 LLM API；同参工具 3 次死循环强制中止
8. **网页会话三级审批**：auto/ai/manual；群管理类一律挂起批准
9. **账号安全**：两步验证 TOTP / 10 个恢复码 / 人脸指纹 passkey / 异地登录提醒
10. **富媒体二进制直传**：file_data base64 ≤5MB（不依赖公网 URL，避免下载失败）

---

## 十一、全方位 FAQ

**Q：为什么走官方接口？**
不需要实体 QQ 号、零风控、协议无关（详见官网对比表）。

**Q：AI 回复乱码/不解析？**
AI 回复含 Markdown 语法时自动走 md 通道（回退纯文本）；普通句子走纯文本。

**Q：语音发出去但听不到/变声语音识别不了？**
QQ 自带转写只覆盖普通语音；**魔音/变声语音 QQ 不转写**——自动回退 `media.asr`（SenseVoice）。

**Q：图片/语音发送失败 40093006/40093007？**
官方富媒体三通道：URL 上传 / 分片 / **二进制直传（≤5MB，file_data base64 进 JSON）**。
本插件默认走二进制直传；>5MB 需分片。

**Q：Agent 会把服务器搞坏吗？**
有 `command-blacklist` 黑名单 + `manual` 人工审批 + 每 30s 审批超时 + 全部命令留痕日志。

**Q：能看插件列表吗？**
默认隐藏（议题 #10），管理员可配置开启 `get_server_plugin_list`。

**Q：玩家不在线能查背包吗？**
能——离线快照 + vanilla playerdata 只读回查。

**Q：怎么让 AI 用语音说话？**
对它说"用语音回答"；它调 `speak_tts`；或配置 `tts.natural-default-voice` 音色描述。

**Q：多关键词搜索怎么工作？**
`web_search` 查询含空格时按空格拆成多个单关键词分别搜，结果按 URL 去重合并。

**Q：本视频/本插件代码是谁写的？**
**由 AI 生成**。已经过核验和全流程测试，但不保证不出问题，请斟酌使用；
遇到问题欢迎提 issue 反馈——你们的需求直接影响后续版本。

---

*本文档由 AI 生成并随版本更新；最后更新：v2.2.0（2026-12-27）*
