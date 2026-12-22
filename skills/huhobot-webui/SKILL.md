---
name: huhobot-webui
title: WebUI 界面风格与配置 schema 指南
description: HuHoBot WebUI 的统一视觉风格、WebUiSchema 表单定义规范、增改配置页面的完整流程与示例。
aliases: [WebUI, 配置界面, 界面风格]
---

# WebUI 界面风格与配置 schema 指南

## 架构一句话

WebUI 表单由**单点 schema** 驱动：`common/Bot/src/main/java/agent/web/WebUiSchema.java`
定义全部分区（SectionSpec）与字段（FieldSpec），前端按 schema 渲染；
后端读写配置走各平台 ConfigManager/AgentConfigReader。**改配置项永远只改 schema + 读取点，不碰前端。**

## 视觉风格（统一形象）

- 定位：管理面板，浅色为主、信息密度高、中文标签；
- 结构：分区卡片（SectionSpec 有 key/title/description/fields），描述是一句"这个区块管什么"；
- 字段类型与渲染形态：

| type | 渲染 | 用途 |
|---|---|---|
| text | 单行输入 | 普通字符串 |
| password | 密文输入 | Secret/AppSecret |
| number | 数字输入 | 端口、秒数、条数 |
| boolean | 开关 | 启用/禁用 |
| select | 下拉 | 枚举（options 列表） |
| list | 多行文本（每行一项） | 群列表/白名单 |

- 描述文案规则：先说"这是什么"，再说"改了会怎样/何时生效"（如"修改后需重启"）；
  涉及平台限制要写清边界（例如被动回复 5 次还是 50 次的判定主体）。

## 添加一个配置项的完整流程（三处 + 一转发）

以新增 `bot.active-per-minute` 为例（真实先例，可直接参照）：

1. **读取点（通用）** `config/AgentConfigReader.java`：
   ```java
   public int botActivePerMinute() { return rawInt("bot.active-per-minute", 60); }
   ```
2. **读取点（Spigot 实际运行）** `server/Spigot/src/main/java/agent/spigot/manager/ConfigManager.java`
   （独立类，不是 AgentConfigReader 子类）：
   ```java
   public int botActivePerMinute() { return plugin.getConfig().getInt("bot.active-per-minute", 60); }
   ```
3. **接口兜底** `provider/ConfigProvider.java` 加 default 方法（其它平台拿默认值）：
   ```java
   default int getBotActivePerMinute() { return 60; }
   ```
4. **Spigot 转发** `HuHoBotSpigot.java`：
   ```java
   @Override public int getBotActivePerMinute() { return configManager.botActivePerMinute(); }
   ```
5. **schema** `web/WebUiSchema.java`：
   ```java
   new FieldSpec("bot.active-per-minute", "Bot 主动消息每分钟上限", "number",
       "官方：企业认证/个人身份证认证 60（默认）；未认证的机器人调为 30。超限发送会排队到下一分钟。")
   ```

AdapterCommon（YamlConfig）与 Forge（ForgeConfigManager）也有独立 playerEventFormat 等
构造点——改 PlayerEventFormat 这类"多平台各自读取"的数据类时**每个平台的构造点都要补**。

## 现有分区清单（新增前先看是否已有归属）

bot（凭据/群列表/发送策略/频控）、update-check、placeholder-api、server（名称/WebUI 端口）、
chat-format、player-events（含播报聚合）、server-notify、markdown、motd、whitelist、
filter-regex、admin、features、agent（AI 配置）、存储/记忆库等。加错分区会让用户找不到。

## 验证方法

- schema 冒烟：`WebUiSchema.toJson()` 解析后断言新字段存在（type/path 齐全）；
- WebUI 页面行为测试在 `tests/webui-memory-workbench.test.mjs`（node 跑）；
- 改 UI 层（非 schema）后必须在真实浏览器过一遍移动端视口（历史上按钮点不动的 bug 全靠真机抓）。

## 截图与图像资产

界面截图存 `docs/screenshots/`。要在 skill/文档里内嵌图像时，
可以把图片转 base64 data URL 直接写入 Markdown：

```
![界面示意](data:image/png;base64,iVBORw0KGgo=...)
```

这是无外链、自包含的图像存法（注意文件体积，适合小图；大图放 docs/screenshots/ 用相对链接）。
