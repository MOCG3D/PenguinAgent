# QQ 模拟网关（MockGateway）

模拟腾讯 QQ bot 网关（WS 协议 op 10/2/0/1/11 + REST），让插件在无真实 QQ 环境下跑通消息链路。

## 已验证（端到端真实网络层）
1. 插件（Paper 真实服务端）配置 `bot.mock-gateway: true` + 假凭据 → 连接本地 WS :9001
2. 握手：mock 发 op 10 Hello → 插件回 op 2 Identify（token present）→ mock 回 op 0 READY
3. 心跳 op 1 → op 11 ACK 正常
4. 事件注入：`events/` 目录写入 JSON → mock 发 op 0 DISPATCH GROUP_AT_MESSAGE_CREATE → 插件侧 Events 收到（事件处理链路激活）

## 已打通
- 插件侧代码：`HuHoBot.isQqMockGateway()` + `QClient.launchClient` 的 mock 分支
  （wslink=ws://127.0.0.1:9001 + 反射把 SDK net 实例字段与 contextManager 实体指向 https://127.0.0.1:8443）

## 受阻点与解法
- SDK 的 **access token 走硬编码 `https://bots.qq.com/`**（AuthV2Base @HttpClient 字面量，无实体占位符可劫持），
  且**沙盒禁止绑定 443**（proot EACCES，setcap 无效）。
- 解法 A（推荐，生产环境通用）：在有 root 的真机/容器上跑 gateway（443 可绑），hosts 把
  sandbox.api.sgroup.qq.com 与 bots.qq.com 指向 127.0.0.1，导入 cert.pem 到 JDK cacerts 即可全链路。
- 解法 B（沙盒内）：应用层事件注入单测——直接构造 GroupMessageEvent 调 GroupMessageHandler，
  覆盖业务用例 5/6/7/9/15/17/18（跳过传输层）。

## 用法
```bash
WS_MODULE=/path/to/ws node gateway.js &        # 需 npm i ws
./cases.sh case1                                # 注入 /帮助 消息
tail -f requests.log                            # 观察插件全部 QQ 请求
```
