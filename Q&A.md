# Q&A.md —— 扩展开发全量知识（从第一个扩展到发布）

> 本文档是扩展（Addon）系统的权威参考：怎么写、怎么用、每种语言怎么做、配置怎么配、
> 什么不能写进扩展、提交前如何过审查。写完扩展遇到问题先来这里查。

---

## 1. 扩展是什么

扩展 = 放进 `plugins/HuHoBotPenguin/addons/<目录>/` 的一个**目录**。
每个目录一个扩展，改完代码**不用重启服务器**，热加载/热卸载/热重载全部支持。

借鉴 DSH（DeepSeek Harness，"一切皆插件"）的设计：
- **声明式元数据**（metadata.yaml，等价 DSH 的插件四导出中的 name/Config）
- **能力注册**（`Bird.registerAddon` / `registerBotCommand`，等价 DSH 的 ctx 注册）
- **热插拔 + 失败回滚**（写前备份 .bak → 重载失败自动回滚，等价 DSH 的 entry.update 语义）
- **配置即接口**（`_conf_schema.json` 声明配置项，等价 DSH 的 Config 声明式配置）

支持的语言：**JavaScript（Rhino）/ Lua / Python（转译）/ Java（编译型）**。

---

## 2. 五分钟写出第一个扩展

```
plugins/HuHoBotPenguin/addons/hello/
├── metadata.yaml        ← 元数据（名字/版本/作者/入口）
└── main.js              ← 入口脚本
```

**metadata.yaml（最小可用的全部内容）：**

```yaml
name: hello
version: 1.0.0
author: 你
description: 我的第一个扩展
entry: main.js
api-version: '1.0'
```

**main.js：**

```javascript
// 玩家进服打招呼
Bird.registerEvent('org.bukkit.event.player.PlayerJoinEvent', function (event) {
    var player = event.getPlayer();
    Bird.tell(player.getName(), '§a欢迎回来，§e' + player.getName() + '§a！');
});

// 注册一个 QQ 命令 /签到 → 在群里回一句话并给玩家发奖励
Bird.registerAddon('hello', '1.0.0', '我的第一个扩展', '你');
Bird.registerBotCommand('hello', '签到', 'say 玩家已签到');
```

保存后不需要重启：管理页/AI 的 `pro_reload_extension` 热加载立即生效。

---

## 3. 元数据（metadata）全格式兼容

按以下顺序探测，**老的扩展不动任何文件也能继续用**：

| 优先级 | 文件 | 格式 | 说明 |
|---|---|---|---|
| 1 | `metadata.yaml` / `metadata.yml` | 简单键值 | 本分支现行格式 |
| 2 | `addon.yaml` / `addon.yml` | 简单键值 | 早期社区别名 |
| 3 | `addon.json` | JSON | 第三方发布格式 |
| 4 | `package.json` | JSON（npm/DSH 式） | `main` 字段 = 入口 |
| 5 | `plugin.yml` | YAML | 旧 Bukkit 发行版包名 |

键名别名自动归一：`main` / `plugin_main` / `plugin-main` / `script` → `entry`；
`apiVersion` / `api_version` → `api-version`。**api-version 只作协商记录，不因版本号拒绝加载**——
能跑就跑，跑不了在日志里给出原因，这是对"从扩展最初出现的版本到今天全部兼容"的承诺。

**推荐写法（新扩展一律用 metadata.yaml）：**

```yaml
name: my-addon          # 只用字母数字-_，别带路径符
version: 1.0.0
author: 你的名字
description: 一句话说清楚扩展干什么
entry: main.js          # 也可以 main.lua / main.py / Main.java
api-version: '1.0'
```

---

## 4. 各语言怎么写（全部细节）

### 4.1 JavaScript（推荐，能力最全）

引擎：Rhino（RhinoBridge），自动注入 **await 兼容层**（`awaitPrelude`），
回调里可以直接 `await`，网络请求像现代 JS 一样写。

```javascript
// 网络请求（fetch 全 4 种重载）
Bird.fetch('https://api.example.com/data', function (res) {
    Bird.broadcast('查询结果: ' + res.body);
});
Bird.fetch('https://api.example.com/push', 'POST', '{"a":1}',
    {'Content-Type': 'application/json'}, function (res) {
    // res.status / res.body
});

// 调度（tick = 1/20 秒）
var id = Bird.runTaskTimer(function () {
    Bird.broadcast('每 100 tick 报一次时');
}, 100, 100);
Bird.cancelTask(id);           // 随时取消
Bird.runTaskLater(function () { /* 5 秒后 */ }, 100);
Bird.runTaskAsync(function () { /* 异步线程，别碰 Bukkit API */ });

// 文件（限定在扩展自己的 DATA_DIR 里，路径穿越会被拒绝）
Bird.saveFile('count.txt', '1');
var text = Bird.readFile('count.txt');
Bird.fileExists('count.txt'); Bird.deleteFile('count.txt'); Bird.listFiles();

// 持久化 KV（每次写入自动落盘）
Bird.setData('sign-count', '3');
Bird.getData('sign-count', '0');   // 第二参为默认值
Bird.getDataKeys(); Bird.removeData('sign-count'); Bird.saveData();
```

### 4.2 Lua

引擎：LuaJ（LuaBridge + LuaCompat 兼容层）。

```lua
Bird.broadcast("Lua 也能打招呼")
Bird.registerEvent("org.bukkit.event.player.PlayerQuitEvent", function (event)
    local name = event:getPlayer():getName()
    Bird.broadcast(name .. " 下线了")
end)
-- 方法调用用冒号（:），Java 字段访问用点（.），和标准 LuaJ 一致
```

### 4.3 Python

不是解释器，是**转译器**（PythonTranspiler → JS 再跑 Rhino）。语法子集：
函数/循环/条件/字符串可用；装饰器、类继承等高级特性不支持。
推荐：逻辑简单的扩展可以用 Python 写，复杂的用 JS。

### 4.4 Java（编译型，性能最好）

`Main.java` 会被 ScriptCompat 转译/编译后加载。适合重度计算型扩展。
注意 Java 版扩展没有热加载的引擎缓存优势，改完代码建议完整 reload。

---

## 5. Bird API 全参考（按用途分类）

**全局注入对象**：`Bird`（本节全部方法）· `Bukkit`（org.bukkit.Bukkit 静态类）
· `server`（Bukkit Server 实例）· `plugin`（主插件实例）· `config`（扩展配置）
· `kv`（KV 存储）· `DATA_DIR`（本扩展数据目录绝对路径）

| 分类 | 方法 |
|---|---|
| 玩家查询 | getOnlinePlayers() getPlayerNames() getPlayer(name) getPlayerExact(name) isOnline(name) getPlayerUUID(player) getDisplayName(player) getGameMode(player) getHealth(player) getFood(player) getPing(player) getDistance(a,b) |
| 玩家操作 | tell(name,msg) giveItem(player,material[,amount[,displayName]]) hasItem(player,mat,amount) removeItem(player,mat,amount) giveExp(player,amount) clearInventory(player) setGameMode(player,mode) addPotionEffect(player,effect,seconds,amplifier) hasPotionEffect / removePotionEffect |
| 世界 | getWorldNames() getBlock(world,x,y,z) getBlockType(world,x,y,z) isBlockType(world,x,y,z,mat) setBlockType(world,x,y,z,mat) getWorldTime / setWorldTime isNight(world) isStorming(world) setWeather(world,storm) |
| 目标与附近 | getTargetBlock(player[,maxDistance]) getBlockPlayerIsOn(player) getNearbyPlayers(player,radius) |
| 广播 | broadcast(msg[,permission]) broadcastChat broadcastActionBar broadcastTitle(title,sub[,fadeIn,stay,fadeOut]) broadcastSound(sound,volume,pitch) |
| 文本 | colorize(& 颜色码) stripColor formatTime(totalSeconds) random(min,max) |
| 调度 | runTask / runTaskAsync / runTaskLater(task,delay) / runTaskTimer(task,delay,period) / runTaskTimerAsync cancelTask(id) cancel() |
| 文件 | readFile saveFile fileExists deleteFile listFiles（锁定 DATA_DIR） |
| 持久化 | setData getData(key[,default]) getDataKeys removeData saveData |
| 网络 | fetch(url,cb) fetch(url,method,cb) fetch(url,method,body,cb) fetch(url,method,body,headers,cb) |
| 冷却 | hasCooldown(key,player) getCooldownRemaining(key,player) clearCooldown(key,player) |
| 面板/插件 | registerAddon(name[,version,desc,author]) registerBotCommand(addon,key,command[,permission,pushMenu]) unregisterBotCommand(key) addonName() |
| 事件 | registerEvent(eventClass, handler) · emit(eventName, data) |

---

## 6. 配置文件（傻瓜式说明 + 推荐参数）

扩展配置分两层：

1. **`_conf_schema.json`**（扩展作者写，放进扩展目录）——声明"我这个扩展有哪些配置项"。
2. **`addons/config/<name>.json`**（运行时生成，服主改）——实际值。改完热生效，不用重启。

**schema 示例（推荐参数直接照抄）：**

```json
{
  "greeting":   { "type": "string",  "default": "欢迎！",  "desc": "进服欢迎语" },
  "cooldown":   { "type": "number",  "default": 60,       "desc": "签到冷却（秒），建议 30~300" },
  "verbose":    { "type": "boolean", "default": false,    "desc": "调试日志，平时关掉" },
  "levels":     { "type": "array",   "default": [1,10,50] }
}
```

脚本里读：`config.get('greeting', '欢迎！')`——**永远带默认值**，配置缺失不会炸。
**推荐参数原则**：一切外部交互必须可配置（URL/文案/冷却）；默认值必须是"不改也能正常跑"的安全值。

---

## 7. Agent Pro 工具（AI 帮你写扩展）

`ai.yml` 里 `agent-pro.enabled: true` 后，AI 获得以下工具（对人也一样可用）：

| 工具 | 作用 | 失败应对 |
|---|---|---|
| pro_status | 引擎/扩展统计状态 | — |
| pro_list_extensions | 列出全部扩展与状态 | — |
| pro_read_extension | 读扩展源码/元数据 | 路径穿越直接拒绝 |
| pro_write_extension | 写/改扩展（**写前自动备份 .bak**） | 备份失败拒绝写入 |
| pro_reload_extension | 热加载 | **失败自动回滚 .bak 并重载**，不会把扩展写死 |
| pro_unload_extension | 热卸载（metadata 写 `_enabled:false`） | 回调全部注销，引擎按 skipped 处理 |
| pro_delete_extension | 删除扩展（含备份与数据目录提醒） | 二次确认 |

网页会话（WebUI 指挥台）没有 QQ 审批通道，会**安全拒绝**需要审批的操作并提示去 QQ 群。

---

## 8. 非敏感数据规范（什么绝不能写进扩展/配置/日志）

- **绝对不要**：API Key、AppSecret、Token、密码、私钥、真实 QQ 群号（示例一律用 `123456`）、服务器真实公网 IP（示例用 `mc.example.com`）、玩家真实个人信息。
- 示例与文档里的"看起来像密钥"的字符串必须明显是占位符：`YOUR_API_KEY`、`<token>`。
- **每次提交前必须过安全门**（见下节），检测到疑似泄密一律拦截。
- 配置/数据目录里已经出现过的真实凭据：在文档与示例中用"占位符+说明"替代，不要引用真实值。

---

## 9. 提交审查：安全门（不过审查无法提交）

本仓库装有 **pre-commit 安全门**（`tools/pre-commit-security-gate.js`）：

- `git commit` 时自动扫描暂存内容（9 类模式：GitHub/Slack/AWS Token、私钥块、
  api_key/app_secret 赋值、Bearer、数据库连接串、password 字面量等）；
- **没有签发（`.work/security-gate-approved`）→ 提交直接失败**；
- 签发与暂存内容指纹绑定——**任何新增/修改都会让签发失效**，必须重新审查；
- 签发前先跑一次扫描，命中即拒签；
- 临时白名单：测试夹具放 `docs/qa-examples/` 或 `deps/` 下。

```bash
# 审查并签发（扫描零命中才会签发）
node tools/pre-commit-security-gate.js --approve
# 然后正常 commit
```

---

## 10. 错误应对 / 兼容 / 回退（FAQ）

**Q: 脚本抛异常会炸服务器吗？** 不会。所有回调都在 try/catch 包裹里，异常打进插件日志（含扩展名与行号）。

**Q: 写坏了扩展，AI 改崩了怎么办？** `pro_write_extension` 写前有 `.bak`，`pro_reload_extension` 失败自动回滚到上一个可工作版本。

**Q: 热卸载后监听器还在跑吗？** 不在。`_enabled:false` 走引擎 skipped 路径，回调全部注销。

**Q: 老格式扩展（plugin.yml 包名/JSON 元数据）能直接放进来用吗？** 能，见第 3 节探测顺序。

**Q: 网络请求失败会阻塞主线程吗？** fetch 全部异步回调；`runTask*` 明确区分主线程/异步线程，异步线程里碰 Bukkit API 是扩展自己的责任（日志会提示）。

**Q: 配置改坏了？** 配置读取带默认值兜底；`_conf_schema.json` 声明的类型不符时回退默认值并告警。

**Q: 两个扩展重名了？** 目录名冲突时后加载的跳过并告警；`registerAddon` 重名会失败返回 false（不炸）。

**Q: 如何让 QQ 群里的 /命令 触发我的逻辑？** `registerBotCommand(addon, key, command, permission, pushMenu)`；需要完整消息处理时用 `registerEvent` 监听 `OnBotCommand` / `OnBotRecvMsg`。

**Q: Folia 上能用吗？** 全部调度走 FoliaScheduler（Folia/Hybrid/Paper 三模式自适应），扩展无需关心。

---

## 11. 测试清单（每个扩展发布前自查）

- [ ] 全新安装：无 config/kv 时首启正常（全部默认值可跑）
- [ ] 二次启动：配置保留、KV 保留、无异常日志
- [ ] 热加载：改代码 → reload → 新逻辑生效
- [ ] 热卸载：unload 后监听器不再触发
- [ ] 崩溃恢复：脚本抛异常不扩散、日志有定位
- [ ] 回滚：故意写坏 → reload → 自动回滚到 .bak
- [ ] 权限：无权限命令不执行；网页会话敏感操作被拒
- [ ] 泄密扫描：`node tools/pre-commit-security-gate.js --approve` 通过
