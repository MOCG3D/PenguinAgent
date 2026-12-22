---
name: huhobot-overview
title: HuHoBot 项目结构与扩展指引
description: HuHoBot/PenguinAgent 仓库的完整架构、模块地图、代码扩展点与修改流程。修改或扩展任何功能前先读这个。
aliases: [项目结构, 架构, 架构地图]
---

# HuHoBot 项目结构与扩展指引

## 一句话定位

QQ 群机器人接入 Minecraft 服务器（多平台插件）：游戏↔QQ 双向聊天、白名单/查询/命令、
敏感词审核、AI Agent（function calling 工具系统）、WebUI 图形化配置。
AGPL-3.0，Java 为主（早期 Kotlin 已手写转 Java）。

## 模块地图（相对仓库根）

```
common/Bot/               ← 核心逻辑（平台无关，Java）
  src/main/java/agent/
    HuHoBot.java          抽象插件主类（ConfigProvider 接口的宿主）
    QClient.java          QQ 收发核心：发送/被动槽位/节流接入/撤回/面板/语音
    ai/
      AgentManager.java   AI 会话循环：工具调用分发、危险工具审批
      AgentTools.java     AI 工具 schema 与实现（buildTools() 注册表）
      GroupManagementApi.java  QQ 群管理 API 封装（通用 request(method,path,body)）
      MediaTools/Pipeline  图像生成/OCR/素材上传
      MemoryStore/MemoryTools  长期记忆（按群隔离）
      AgentSession.java   会话状态
      ChatAiCommands.java /chat AI 指令
    messaging/
      OutboundThrottle.java    出站节流：按目标串行+频控+每日额度
      BroadcastAggregator.java 进退服/死亡播报窗口聚合
      PassiveReplyLedger.java  被动回复槽位（60min TTL、quota 上限）
      C2cMsgData.java          单聊 payload 扩展（suggest_prompt/is_wakeup）
    events/
      GroupMessageHandler.java  群消息入口（@解析、指令分发、msg_id 去重）
      C2cMessageHandler.java    单聊入口
      richmedia/RichMediaHandler.java  图片/视频/文件
      commands/                 指令类：BaseCommand + 各指令组
    provider/  ConfigProvider.java（配置接口）+ ChatFormat/PlayerEventFormat 等数据类
    config/    AgentConfigReader.java（通用配置读取）
    web/       WebUiSchema.java（WebUI 表单 schema，单点定义）
    tasks/     TimedTaskManager（cron/间隔定时任务）
server/
  Spigot/          Bukkit/Paper 实现（主平台，HuHoBotSpigot.java + manager/ConfigManager.java）
  AdapterCommon/   YamlConfig 等平台适配公共层
  Proxy / Bootstrap  代理端与运行时下载引导器
platform/
  Nukkit/ Allay/ Fabric/ Forge/   其它平台（Forge/Fabric 单独构建）
tests/
  qq-mock/         QQ 模拟网关（WS+REST mock，端到端链路测试）
tools/
  pre-commit-security-gate.js  git 提交安全门（泄密扫描+审查签发）
  gitfast/                     Git 快提交系统（终端 TUI 工具）
deps/qqpd-bot-java/  QQ 官方机器人 SDK（git submodule，Kloping）
```

## 关键数据流

1. 入站：WS 事件 → `GroupMessageHandler.onGroupMessage`（msg_id 去重 → @解析 → 指令分发 → AI）
2. AI 回复：`AgentManager` 循环，工具调用进 `executeGroupTool` 的 switch 分发 → `AgentTools` 实现
3. 出站：所有发送必须走 `QClient`（统一被动槽位 + OutboundThrottle 节流），
   **禁止绕过 QClient 直接调 SDK send**

## 如何添加一条 QQ 指令（最快扩展点）

1. 在 `agent/events/commands/` 选一个合适的指令组类（或新建类 extends BaseCommand）；
2. 加方法并打注解：
   ```java
   @Commands(command = "我的指令", describe = "中文描述", onlyAdmin = false)
   public void myCommand(HuHoBot plugin, GroupMessageEvent event, String params) {
       // params 是指令名后的原始文本
   }
   ```
3. 新类需在 `GroupMessageHandler` 构造器里 `registerCommand(new MyCommands());`；
4. WebUI 的指令开关会自动发现新指令（读 ALL_REGISTERED_COMMANDS）。

方法签名约定：`(HuHoBot, GroupMessageEvent, String)` 按需取前几个参数，顺序固定。

## 如何添加一个 AI 工具（function calling）

1. `AgentTools` 加常量 `TOOL_XXX = "xxx"`；
2. 在 `buildTools()` 里 `tools.add(simpleToolWithParams(TOOL_XXX, "中文描述", 参数名数组, 参数说明数组));`
   （描述写得越清楚，模型调用越准）；
3. `AgentManager` 两处接线：
   - 主循环 case 组（约 "TOOL_GET_GROUP_INFO:" 一组）——危险工具同时加进 `DANGEROUS_TOOLS`（会触发人工审批）；
   - `executeGroupTool` 的 switch 加执行分支；
4. 群管理类 API 优先在 `GroupManagementApi` 封装（复用通用 `request()`，自带鉴权头与错误码解析）。

## 如何添加 WebUI 配置项（三点必须同步）

1. `AgentConfigReader`（通用）与 **`server/Spigot/.../ConfigManager.java`**（Spigot 实际运行读取点，
   独立类不是 AgentConfigReader 子类！）都加读取方法；
2. `ConfigProvider` 接口加 default 方法（其它平台兜底默认值）；
3. `web/WebUiSchema.java` 加 FieldSpec（type: text/number/boolean/select/list/password）。
   平台侧 HuHoBotSpigot 需要一个 @Override 转发方法。

## 如何修改出站消息行为

- 发送节奏/额度：`messaging/OutboundThrottle.java`（常量在文件头，均有注释）
- 播报聚合：`BroadcastAggregator`，窗口配置键 `player-events.broadcast.aggregate-window-seconds`
- 被动槽位：`PassiveReplyLedger`（TTL 60 分钟；单聊 4 次/群 5 次/管理员群 50 次）
- 新消息类型字段：扩展 `messaging/C2cMsgData.java`（fastjson getter 命名即 JSON key）

## 平台差异要点

- Spigot 配置：`plugins/<插件名>/config.yml` + `ai.yml`，读点在 ConfigManager（aiGetInt 混合回退）
- 群级配置：`groups/<群OpenID>/config.yml`（指令开关/面板按群生效）
- Forge/Fabric 不在根 settings.gradle.kts，是独立构建工程

## 修改前必读（踩坑清单）

- 任何代码改动：`JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64 ./gradlew :common-Bot:compileJava`
  （宿主 JDK 25 + Kotlin 2.2.20 会崩，必须 JDK21 跑 Gradle）
- 提交会被 `tools/pre-commit-security-gate.js` 拦截（泄密扫描），改完先
  `node tools/pre-commit-security-gate.js --approve` 再 commit
- 手机/proot 沙盒 `Thread.sleep` 会漂移（实测 sleep(1000)→3.6s）：测试断言一律轮询最终状态，
  不要做 sleep 时长断言
- catch(Throwable){null} 会把依赖缺失变成静默失效（历史上 sqlite-jdbc 缺失导致整个存储层失效），
  排查先看 jar 里依赖类是否存在：`unzip -l xxx.jar | grep -c org/sqlite`
- 编辑工具偶发不生效/读到缓存：以编译结果为准
