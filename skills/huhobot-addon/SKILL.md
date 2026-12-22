---
name: huhobot-addon
title: HuHoBot Addon 脚本扩展编写指南
description: 用 JavaScript/Lua/Java/Python 为 HuHoBot 编写 addons 脚本扩展：目录结构、Bird API 全表、事件/命令/任务/存储/HTTP、安装与调试。写任何 addon 前先读。
aliases: [Addon, 脚本扩展, Bird API, addons]
---

# HuHoBot Addon 脚本扩展编写指南

## 一句话

在 `plugins/HuHoBotPenguin/addons/<目录名>/` 放一个入口脚本（`main.js` / `main.lua` /
`Main.java`，旧 `main.py` 自动转译），通过全局 `Bird` 对象获得服务器与 QQ 机器人全部能力；
`/huhobot scripts reload` 热重载。主包**内置 Rhino JS + LuaJ 运行时**，无需装任何外部语言。

官方文档：docs/spigot-script-addons.md（本文是其完整展开 + 实战）。

## 目录结构

```
plugins/HuHoBotPenguin/addons/我的扩展/
├── main.js            # 入口（三选一：main.js / main.lua / Main.java）
├── metadata.yaml      # 可选：name/version/author/description/entry
└── ...                # 其它资源文件（readFile 可读）
数据目录（重载不删）：
plugins/HuHoBotPenguin/data/addons/data/<扩展名>/     # getData/setData
plugins/HuHoBotPenguin/data/addons/config/<扩展名>/   # 配置
```

命令：

```
/huhobot scripts reload [目录名]                          # 热重载（撤销旧命令/监听/任务）
/huhobot scripts install <目录名> <HTTPS地址[,镜像]> <SHA256>  # 下载+校验，不自动执行
/huhobot modules install <字体名> <HTTPS地址[,镜像]> <SHA256>  # 装字体
```

## 第一个 JS 扩展

```javascript
Bird.log('我的扩展已就绪');

Bird.onCommand('签到', function(sender, label, args) {
    // sender 是 Bukkit Player/CommandSender
    var name = sender.getName();
    var today = Bird.formatTime(new Date(), 'yyyy-MM-dd');
    var key = 'sign:' + name + ':' + today;
    if (Bird.getData('签到', key)) {
        Bird.tell(sender, '§e今天已经签到过啦');
        return;
    }
    Bird.setData('签到', key, true);
    Bird.giveItem(sender, 'GOLD_INGOT', 3);
    Bird.tell(sender, '§a签到成功，获得 3 个金锭！');
});

Bird.runTaskTimer(function() {
    var n = Bird.getOnlineCount();
    if (n > 0) Bird.log('在线: ' + n);
}, 20 * 60, 20 * 60);   // 每分钟
```

## Bird API 全表（100+ 方法，按域分类）

### 日志与消息
`log(msg)` `warn(msg)` `tell(player, msg)` `tell(playerName, msg)` `broadcast(msg[, permission])`
`broadcastChat(msg[, permission])` `sendTitle(player, title, subtitle[, fadeIn, stay])`
`broadcastTitle(...)` `sendActionBar(player, msg)` `broadcastActionBar(msg)` `colorize(msg)`
`stripColor(msg)` `playSound(player, sound)` `broadcastSound(sound)` `spawnParticle(...)`

### QQ 机器人互通
`sendBotText(text)` — 发 QQ 群消息　`sendBotMarkdown(markdown)` — 发 Markdown 卡片
`registerBotCommand(name, callback)` / `unregisterBotCommand(name)` — QQ 侧自定义指令

### 玩家查询与操作
`getPlayer(name)` `getPlayerExact(name)` `getOnlinePlayers()` `getOnlineCount()` `getPlayerNames()`
`isOnline(name)` `getHealth/setHealth` `getFood/setFood` `getGameMode/setGameMode`
`getItemInHand` `giveItem(player, material, count)` `removeItem` `hasItem` `giveExp`
`clearInventory` `addPotionEffect/hasPotionEffect/removePotionEffect`
`kick(player[, reason])` `teleport(player, world, x, y, z[, yaw, pitch])`
`getDisplayName/setDisplayName` `getPlayerUUID` `getPing` `getMaxPlayers`

### 世界与方块
`getBlock(world, x, y, z)` `getBlockType` `setBlockType` `isBlockType` `getTargetBlock(player)`
`getBlockPlayerIsOn` `getNearbyPlayers(player, radius)` `getDistance(a, b)`
`getWorldNames()` `getWorldTime/setWorldTime` `isNight` `isStorming/setWeather`
`strikeLightning(world, x, y, z)` `runAt(world, x, y, z, task)`

### Bukkit 事件（可选优先级）
`onEvent('PlayerJoinEvent', function(event) {...})` — event 是真实 Bukkit 事件对象
`onEvent('PlayerMoveEvent', 'MONITOR', callback)` — 事件类名用 Bukkit 全名，JS 里可省包名

### 任务调度（Folia 兼容）
`runTask(task)` `runTaskLater(task, delayTicks)` `runTaskTimer(task, delay, period)`
`runTaskAsync(task)` `runTaskTimerAsync(task, delay, period)` `runForPlayer(player, task)`
`cancelTask(id)` `sleep(ms)` / `waitTicks(ticks)`（JS 侧异步等待辅助）

### 持久化与文件
`getData(addon, key)` `setData(addon, key, value)` `deleteData` `getDataKeys` `saveData`
`readFile(path)` `writeFile/saveFile(path, content)` `fileExists` `deleteFile` `listFiles`

### 网络
`fetch(url[, options])` → HttpResult（status/body/headers），适合调公共 API
`sendDiscordWebhook(url, payload)` `sendDiscordEmbed(...)`

### 服务端命令
`runCommand('say hi')`（控制台）`runCommandAs(player, 'spawn')`（以玩家身份）

### 其它
`getServer()` `random(a, b)` `formatTime(date, pattern)` `setCooldown(key, seconds)` /
`hasCooldown` / `getCooldownRemaining` / `clearCooldown`（内置冷却工具）
`emit(name, payload)` + `on(name, callback)`（扩展间通信）

## 语言支持与兼容层（1.24+）

| 语言 | 引擎 | 说明 |
|---|---|---|
| JavaScript | Rhino 1.9.1（ES6 模式） | 箭头函数/模板串/let/解构/Promise 原生支持；**class 与 async/await 会被自动降级改写**；没有 npm/DOM |
| Lua | LuaJ 3.0.1（Lua 5.2） | 直接跑；兼容层去 shebang、补 table.move/utf8 |
| Python | 无引擎，**子集转译为 JS** | def/class/if/for/try、推导式、f-string、切片可用；`import`（只警告跳过）、with、装饰器、async 不支持，报错带行号 |
| Java | 完整 JDK | 实现 `agent.spigot.scripting.AddonProgram`：`start(BirdScriptApi api)` + 可选 `stop()`；需服务器装 JDK |

**Rhino JS 里的 Java 互操作是全开的**：`var Arrays = java.util.Arrays;`
可以直接 import 任意 Bukkit/Java 类写复杂逻辑——这是 JS 扩展的真实上限。

## 实战范式：QQ↔游戏联动的签到播报

```javascript
// 游戏内 /签到 + QQ 群同步播报
Bird.onCommand('签到', function(sender) {
    if (Bird.hasCooldown('sign:' + sender.getName(), 60)) {
        Bird.tell(sender, '§c操作太快，' + Bird.getCooldownRemaining('sign:' + sender.getName()) + ' 秒后再试');
        return;
    }
    Bird.setCooldown('sign:' + sender.getName(), 60);
    Bird.setData('签到', 'count:' + sender.getName(),
        (Bird.getData('签到', 'count:' + sender.getName()) || 0) + 1);
    var msg = sender.getName() + ' 完成了第 ' + Bird.getData('签到', 'count:' + sender.getName()) + ' 次签到';
    Bird.tell(sender, '§a✔ ' + msg);
    Bird.sendBotText('📅 ' + msg);   // 同步到 QQ 群
});
```

## 调试与发布

- 日志看服务器控制台（`Bird.log` 前缀为扩展名）；改完 `/huhobot scripts reload` 即时生效；
- 分发给他人：打包目录为 zip，接收方放 addons/ 后 reload；或托管在 HTTPS 上用
  `scripts install <名> <URL[,镜像]> <SHA256>`（镜像前缀可用 gh-proxy.com 加速，校验不通过不执行）；
- 提交到仓库时遵守安全审查：脚本里不得包含任何真实 token/群号。

## 能力边界（诚实声明）

- JS 扩展运行在服务器 JVM 内，**能做 Bukkit 权限内的任何事**——只安装可信来源的扩展；
- 事件回调在主线程（MONITOR 优先级除外），重逻辑放 runTaskAsync；
- 跨平台（Nukkit/Allay/Proxy/Forge/Fabric）的 addons 支持以宿主版本实际能力为准，
  检测方式与补齐方案见 HuHoBot-AddonKit 扩展组件文档。
