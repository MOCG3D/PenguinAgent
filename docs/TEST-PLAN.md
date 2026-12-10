# 测试全流程日程（TEST-PLAN）

> 状态标记：✅ 已完成 · 🔄 进行中 · 📋 已排程 · ⛔ 受阻（附原因）

## 一、真实服务端矩阵（加载/启用/二启回归）

| 平台 | 版本 | 状态 | 备注 |
|---|---|---|---|
| Paper | 1.21.11 | ✅ 两启全过 | 实测发现并修复 BranchMigration 上游既有真 bug |
| Folia | 1.21.11 | ✅ | 调度模式 folia 识别正确 |
| Nukkit (PNX) | 3.0.8 | ✅ 两启全过 | 需 PNX 官方 `--add-opens=java.base/java.lang=ALL-UNNAMED` |
| Allay | 0.16.0 | ✅ 两启全过 | 迁移 YAML 修复回归验证 |
| Velocity | 3.6.0-SNAPSHOT-613 | ✅ | Proxy java.jar，Redis 未启用降级正确 |
| Fabric | 1.21.4 | ✅ | 真实模组加载（fabric-api 0.119.4 依赖），Done 8.5s |
| Forge | 1.20.1-47.4.29 | ✅ | mod:huhobotpenguin 识别 + SQLite + Done 35s |
| BungeeCord | latest | ✅ | Proxy java.jar 完整启用（横幅/BungeeCord·启动/SQLite/WebUI 5678/密码/QQ 降级全对；07:00 直连 ci.md-5.net 成功 24.7MB）|
| Fabric 其余 | 1.19.4/1.20.1/1.20.4/1.21.1/1.21.8 | 📋 | 编译矩阵已过；每版实测约 10-15 分钟 |
| Forge 其余 | 1.20.4/1.21.1/1.21.4/1.21.8 | ✅1.21.4 📋余 | 1.21.4-54.1.22 实测：Done 15.8s + config 生成 + 0 异常 |
| Fabric 1.20.1 实测 | — | ⚠️→✅ | **抓到坏 jar**：build/matrix 里 1.19.4~1.21.1 是 INSTANCE 修复前旧产物（Fabric 1.20.1 真实服务端 NoSuchFieldError 实锤）→ 已重跑矩阵并重传 |

## 二、QQ 模拟环境（最重要的待办，方案已验证可行）

**可行性依据**：SDK `Starter.java:345` 支持 `wslink` 配置——"配置后将不再通过 /gateway 请求获取地址
(wss://api.sgroup.qq.com/websocket)"。→ 本地起模拟网关，插件直连，**无需真实腾讯环境**。

### 架构

```
[Paper 实例] ← plugins/HuHoBotPenguin（配置 app-id/secret + wslink=ws://127.0.0.1:9001）
      ↑↓ WS（QQ bot 网关协议：op 10 Hello → 鉴权 → op 0 DISPATCH）
[MockGateway]（自研，Node/Java，端口 9001）
      ↕ HTTP（REST api mock：发消息/审核回执/面板，端口 9002，SDK http base 可配置则配，否则 hosts+本地 TLS）
[测试剧本]（JSON 用例：群消息序列 → 期望输出）
```

### 剧本用例（全部排程）

| # | 用例 | 断言 |
|---|---|---|
| 1 | 群文本消息 → /huhobot 帮助 | 回复文本包含命令清单 |
| 2 | /查在线 | MOTD 或本地渲染图片（PNG 魔数 + 尺寸合理）|
| 3 | /背包 <玩家> | 离线快照不存在时友好报错；存在时渲染图 |
| 4 | 未知命令 | 友好提示（非堆栈）|
| 5 | 敏感词消息 | 审核拦截 + 撤回调用（mock 收到 DELETE）|
| 6 | /绑定 <验证码> | 绑定成功 + 数据库落库（SQLite 查询断言）|
| 7 | 强制绑定开启 + 未绑定进服 | 被踢出画面含验证码 |
| 8 | 命令面板同步 | mock 收到键盘/markdown JSON 结构合法 |
| 9 | 面板重复行修复 | 同名命令只出现一次 |
| 10 | @机器人 | 触发 AI 对话（mock LLM base → 本地 echo LLM）|
| 11 | AI 工具调用 | mock LLM 下发 tool_call → 插件执行 get_server_status → 结果回传 |
| 12 | 生图链路 | 触发玩家信息卡渲染 → 回传 PNG（像素级已有渲染回归保障）|
| 13 | WS 断线重连 | mock 主动断开 → 插件按退避重连（日志断言）|
| 14 | HTTP 429/500 | 限速退避、不崩、消息不丢（重试队列）|
| 15 | 被动回复额度 | 超额度后转主动消息或静默（按 send-policy）|
| 16 | 30 秒撤回窗口 | 撤回调用在窗口内 |
| 17 | 多群隔离 | A 群白名单命令在 B 群不可用 |
| 18 | 私聊/群聊路由 | 单聊与群聊各自通道正确 |

### 当前进度（2026-12-11）
- ✅ MockGateway 实现（WS op10/2/0/1/11 + REST + events/ 目录注入 + requests.log 全记录）
- ✅ 端到端 WS 链路：Paper 真实服务端插件 → 本地网关 握手/鉴权(token)/READY/心跳/事件注入 **全通**
- ✅ 插件侧 mock 开关：`bot.mock-gateway: true`（HuHoBot.isQqMockGateway + QClient mock 分支）
- ⚠️ HTTP REST 回复链路受阻：access token 硬编码 bots.qq.com:443 + 沙盒禁绑 443（解法 A/B 见 tests/qq-mock/README.md）
- ✅ TLS：自签证书（SAN 含 127.0.0.1）+ JDK cacerts 导入；hostname 验证通过（/users/@me 到达 mock）
- 📋 用例 1-18：等 HTTP 链路解锁（解法 A 真机）或应用层注入（解法 B）后逐条执行

### 验收标准
- 每条用例写成可重复执行的脚本（`tests/qq-mock/case-XX.*`），输出 PASS/FAIL；
- 18 条全 PASS 才算"QQ 链路测试通过"；
- mock 网关代码入库 `tests/qq-mock/`，任何人可复现。

## 三、JVM 单元测试

- common-Bot 全部 ✅（持续）
- Spigot 116 项 ✅（BranchMigration 修复后需补充：迁移写入 YAML 合法性断言，防回归）📋

## 四、安全

- pre-commit 安全门 ✅（指纹绑定 + 9 类泄密模式 + 无签发拒绝提交）
- 依赖 CVE 扫描 📋：`mvn dependency:analyze` / OWASP dependency-check 对 sqlite-jdbc/snakeyaml/fastjson/netty 定版
- fastjson 版本是否 ≥1.2.83（反序列化 CVE 修复线）📋
- WebUI 鉴权路径遍历/越权复测 📋

## 五、执行顺序建议

1. QQ 模拟网关 + 用例 1-5（核心链路）→ 2. 用例 6-12（业务链路）→ 3. 用例 13-18（异常/网络）
4. Fabric/Forge 其余版本实测 → 5. CVE 扫描与依赖升级 → 6. BungeeCord（等镜像）

## 六、安全与代码体检结论（2026-12-11 06:55）

- ✅ **13 处 .INSTANCE 全部判定合法**：均为 SDK（qqpd-bot-java）Kotlin object 模式的正确引用
  （Starter.APPLICATION.INSTANCE / LoggerImpl.INSTANCE / Unit.INSTANCE / EmptyCoroutineContext.INSTANCE），0 处问题。
- ✅ **CVE：实际打包 fastjson 2.0.66**（shadow jar META-INF pom.properties 确认）——fastjson2 系列，
  1.x 的 autoType 反序列化 CVE（CVE-2022-25845 等）不适用；2.0.66 为 2025 新版，无已知严重 CVE。
- ✅ 全量测试回归 BUILD SUCCESSFUL；构建参与 8 模块 0 KT 确认。
- ✅ 安全门补盲点：pem/p12/key/crt/env 纳入扫描。
- 📋 待办：空 catch 146 处抽查处加固；QQ 用例解法 B（应用层事件注入单测——需构造 SDK GroupMessageEvent，
  探明 SDK 事件构造器后逐条实现）；BungeeCord 镜像寻找。

## 七、QQ 用例解法 B 实现路径探明（2026-12-11 07:30）

- SDK 事件链：`GroupMessageEvent`（接口）→ 实现类 `io.github.kloping.qqbot.impl.message.v2.BaseGroupMessageEvent`
  （构造需 Contact/Member/V2MsgData 链）；回复直接调 `QClient.replyText`（静态，依赖 starter.APPLICATION）。
- 实现方案：单测中反射把 `QClient.starter` 字段设为 mock Starter（token 获取走 mock HTTP 或预置 AccessToken），
  构造 BaseGroupMessageEvent 注入 → 断言 replyText 到达 mock（沿用 requests.log 断言模式）。
- 工程量：SDK 内部类构造链较深（~2-3 轮）。**优先级排在真实服务器/容器环境使用解法 A 之后**——
  解法 A 在有 root 的环境一次配好即可跑全部 18 条用例（含网络异常类 13/14，B 无法覆盖）。
