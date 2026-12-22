---
name: huhobot-dev
title: HuHoBot 开发构建测试提交流程
description: HuHoBot 的编译命令、JDK 选择、测试方法（qq-mock/单测/pyte 级验收）、git 提交安全门与发布流程。改代码前读一遍能避开全部环境坑。
aliases: [开发流程, 构建, 编译, 测试]
---

# HuHoBot 开发构建测试提交流程

## 编译（最重要：JDK 选择）

宿主 JDK 25 跑 Kotlin 2.2.20 会崩（JavaVersion.parse "25.0.4" IllegalArgumentException），
**必须用 JDK 21 跑 Gradle**：

```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64 ./gradlew :common-Bot:compileJava -q
# 多模块一起验证：
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64 ./gradlew \
  :common-Bot:compileJava :server-AdapterCommon:compileJava :server-Spigot:compileJava
```

- 模块名：`common-Bot` / `server-AdapterCommon` / `server-Spigot` / `server-Proxy` /
  `platform-Nukkit` / `platform-Allay` / `server-Bootstrap`（带冒号）。
- Forge/Fabric 不在根 settings.gradle.kts，是独立工程，单独构建。
- 只改了 common 就先编 common，再编受影响平台；`-q` 只看错误。

## 测试

### 1) 纯逻辑冒烟（最快）

common-Bot 无独立 test 目录时，用临时 main + 已编译 classpath 直跑：

```bash
FJ=$(find /root/.gradle/caches -path "*fastjson*" -name "fastjson-*.jar" | head -1)
java -cp "common/Bot/build/classes/java/main:$FJ" 你的测试类
```

断言要点（沙盒实测教训）：
- **Thread.sleep 会漂移**（实测 sleep(1000)→3.6s）：等待一律轮询最终状态
  `while (!cond && elapsed < max) sleep(150)`，绝不做"耗时必须 < X"断言；
- 多线程写共享容器，主线程读取也要拿同一把锁（否则 JVM 可见性假失败）；
- fastjson2 单跑需要三个 jar：fastjson（兼容层）+ fastjson2 + fastjson2-extension。

### 2) QQ 链路模拟（tests/qq-mock）

模拟腾讯网关（WS op 10/2/0/1/11 + REST），无真实 QQ 环境跑通消息链路：

```bash
cd tests/qq-mock && cat README.md   # 先读，含受限点与解法
WS_MODULE=/path/to/ws node gateway.js &
./cases.sh case1        # 注入 /帮助 消息
tail -f requests.log    # 观察插件全部 QQ 请求
```

SDK 的 access token 走硬编码 bots.qq.com 且沙盒禁绑 443 → 全链路需真机/容器；
沙盒内用"应用层事件注入"（构造 GroupMessageEvent 直接调 Handler）。

### 3) 服务端真实加载测试

Paper 下载：`https://fill.papermc.io/v3/projects/paper/versions/<ver>/builds`
→ downloads['server:default'].url；控制台：
`{ sleep 10; echo "命令"; echo stop; } | java -jar paper.jar --nogui`。

## git 提交（有安全门）

```bash
# 1. 暂存后先过安全门（泄密扫描 + 指纹签发）
node tools/pre-commit-security-gate.js --approve
# 2. 再提交（安全门比对签发，未签发会拦截）
git commit -m "feat: ..."
```

- 门会拦"有新改动未重新审查"：每轮改完重新跑 --approve。
- 提交信息用中文，格式：`feat:/fix: 主题` + 空行 + 要点列表（项目历史均如此）。
- **绝不能进仓库**：AppID/Secret、token、真实群 OpenID 绑定的配置文件、测试数据。
  提交前自查：`git diff --cached | grep -iE "token|secret|password|sk-"`。

## 版本与发布

- 版本号在 gradle.properties / plugin.yml；CHANGELOG.md 每次功能更新补段
  （新增段放对应版本节内，描述面向用户而非提交信息复制）。
- Release 资产：完整版 + lean 版（-Plean 零资产，运行时下载）双轨；
  OTA 清单 MEU.json（**不接受下载地址字段**，只认 version 推导的官方仓库 Release 资产）。

## 高频踩坑速查

| 现象 | 真因与解法 |
|---|---|
| Gradle 起不动/JavaVersion 崩 | 用 JDK21：JAVA_HOME=…java-21… |
| 编译过了行为不对 | 编辑工具偶发不生效/读到缓存 → grep 落地文件确认，以编译产物为准 |
| 新配置项不生效 | Spigot 实际读点是 ConfigManager（独立类），不是 AgentConfigReader；两处都要加 |
| 消息发不出 | 是否绕过 QClient？被动槽位耗尽？OutboundThrottle 每日额度拒绝（看日志"降级"） |
| catch 吞错静默失效 | catch(Throwable){null} 是反模式；先查依赖是否进 jar（unzip -l | grep） |
| 沙盒测试偶发失败 | sleep 漂移/调度噪声；改轮询最终状态，失败先看 FakeReader/日志再怪代码 |
| Maven/Gradle 离线 | 加 `-o`（依赖已缓存 ~/.m2 / gradle caches） |
| 找不到 pkill 目标 | `pkill -f` 会自杀（匹配到自己）；用 fuser -k 端口/tcp |
