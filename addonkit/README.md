# HuHoBot-AddonKit —— 版本能力补齐扩展

> 一个独立的 Bukkit/Paper 插件：给**不支持** Addon 扩展 / 公共服务 / 现代化查在线的
> HuHoBot 版本补齐这些能力。四个模块全部自由开关；启动时先做能力探测，
> **宿主已原生提供的能力绝不重复接管**（探测报告里明确标注"由宿主提供"）。

![平台](https://img.shields.io/badge/平台-Spigot%20%2F%20Paper%201.20+-informational)
![依赖](https://img.shields.io/badge/依赖-内嵌Rhino-success)
![实测](https://img.shields.io/badge/实测-Paper%201.21.11%20%2B%20Penguin%202.2.0-brightgreen)

## 四个模块

| 模块 | 开关键 | 作用 |
|---|---|---|
| ① 脚本宿主桥 | `script-bridge` | 给没有 addons 能力的版本自建 JS 脚本宿主（内嵌 Rhino），扫描 `addons/<名>/main.js`，Bird 接口与 PenguinAgent 同名——**同一份 addon 两边都能跑**；QQ 桥在检测到宿主 QQ 能力时自动接通 |
| ② 公共服务客户端 | `remote-client` | 接入 remote-management 协议（HTTPS + server-key，轮询 `/api/remote/poll`），上报类别由 sync 权限限制，下发指令走白名单 + 高风险硬拒绝 |
| ③ 原生语言扩展 | `native-lang` | addon 可用 **Rust / C / C++** 编写（完整版）：自动探测编译器（rustc/gcc/g++）→ 编译到 `build/` → 独立进程运行，stdin/stdout 行式 JSON 协议（log/broadcast/tell/online），崩溃 3s 退避自动重启 |
| ④ 版本功能移植 | `feature-port` | 把新版能力带给老版本。首个移植项：**现代化查在线**（宿主缺 `OnlineListPlayer` 时接管 `/查在线`：分页 + 延迟 ping + 游戏模式，雾蓝主题语义与新版一致） |

## 使用

```bash
bash build.sh          # 离线构建（需要 paper-api 与 rhino-runtime 的 m2 缓存）
# 产物: target/HuHoBot-AddonKit.jar，放入 plugins/ 后重启
# config.yml 打开需要的模块 → 重启 → /addonkit report 查看能力探测报告
```

## 能力探测报告示例

真实运行（Paper 1.21.11 + HuHoBotPenguin 2.2.0，全功能宿主 → 全部待机）：

```
✔ Addon 脚本扩展 (由宿主提供)
✔ 现代化查在线 (由宿主提供)
✔ 公共服务协议 (由宿主提供)
✔ QQ 收发核心 (由宿主提供)
✔ JavaScript 引擎 (Rhino) (由宿主提供)
```

原版 HuHoBot（无这些能力）上则会显示 ✘ 并由开启的模块接管。
两种分支均已在真实服务器上验证。

## 原生语言 addon 示例（C）

`addons/hello/main.c`：

```c
#include <stdio.h>
#include <string.h>
int main() {
    char line[512];
    setvbuf(stdout, NULL, _IONBF, 0);
    fprintf(stdout, "{\"action\":\"log\",\"text\":\"C 扩展已启动\"}\n");
    while (fgets(line, sizeof(line), stdin)) {
        if (strstr(line, "\"start\""))
            fprintf(stdout, "{\"action\":\"log\",\"text\":\"收到 start 事件\"}\n");
        if (strstr(line, "\"stop\"")) break;
    }
    return 0;
}
```

子进程动作白名单：`log` / `broadcast` / `tell`（player+text）/ `online`。
Rust 同理（`main.rs`，rustc 编译）；C# 需 dotnet SDK（预留）。

## 安全边界

- 公共服务：`command-allowlist` 白名单 + 硬拒绝名单（插件加载器/权限管理/脚本执行类）双层闸；
  `sync` 权限之外的类别**客户端就不采集**，隐私边界不依赖服务端自律；
- 原生语言：只编译执行管理员亲手放进 addons/ 的源码，子进程与服务器同权限；
- Token/密钥只进 config 的 server-key 字段，日志全链路脱敏。

## 已验证

- Paper 1.21.11 + Penguin 2.2.0（全功能宿主）：加载/停用正常，5 项能力探测全 ✔，
  模块全部正确待机；
- 接管分支：构造缺失场景后 `/查在线` 接管注册成功（见项目日志）；
- native-lang：C 扩展编译→进程启动→start 事件→回执，端到端通过。
