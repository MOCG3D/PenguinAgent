---
name: huhobot-webui
title: WebUI 冰蓝控制台风格与配置 schema 指南
description: HuHoBot WebUI 的统一视觉规范（冰蓝控制台设计 token 考古自 v1.21→v1.22 重构版）、WebUiSchema 表单定义、增改配置页面的完整流程。任何 WebUI/风格相关工作先读。
aliases: [WebUI, 配置界面, 界面风格, 冰蓝控制台, ice-blue]
---

# WebUI 冰蓝控制台风格与配置 schema 指南

## 架构一句话

WebUI 表单由**单点 schema** 驱动：`common/Bot/src/main/java/agent/web/WebUiSchema.java`
定义全部分区（SectionSpec）与字段（FieldSpec），前端按 schema 渲染；
后端读写配置走各平台 ConfigManager/AgentConfigReader。**改配置项永远只改 schema + 读取点，不碰前端。**

前端是**零依赖原生 HTML/CSS/JS**（`common/Bot/src/main/resources/webui/{index,style,app}`），
SVG sprite 内联图标、分组导航、卡片设置、未保存守卫、Ctrl/Cmd+S 保存。

## 视觉风格：冰蓝控制台（统一规范，不得偏离）

**出处考古**：这套风格定型于 v1.21.0→v1.22.0 之间的前端重构
（提交 `b80df1f` / `7fd0e0a`，"rebuild frontend with lightweight ice-blue console"）。
它是当前所有 WebUI 页面（含 management 管理页、Agent 指挥台）的唯一参照风格。
新页面/新组件必须完全对齐以下 token，**不得引入别的配色体系或组件形态**。

### 设计 token（摘自 style.css :root，逐字对齐）

```css
:root {
    /* 深色底，冰蓝 accent */
    --bg: #060a12;              /* 页面底 */
    --bg-deep: #04070d;         /* 更深层 */
    --sidebar: #080f1b;         /* 侧栏 */
    --surface: #0c1524;         /* 卡片一 */
    --surface-2: #101b2d;       /* 卡片二（悬浮层） */
    --surface-3: #142137;       /* 卡片三（激活态） */
    --input: #08111f;           /* 输入框底 */
    --line: rgba(151, 181, 219, 0.12);         /* 分隔线 */
    --line-strong: rgba(151, 181, 219, 0.22);
    --text: #e9eff9;            /* 主文本 */
    --muted: #93a4bd;           /* 次要文本 */
    --faint: #5e708a;           /* 弱化文本 */
    --accent: #67e8f9;          /* 冰蓝主色 */
    --accent-strong: #22d3ee;   /* 冰蓝加深（hover/主按钮） */
    --accent-ink: #05212a;      /* 冰蓝上的文字 */
    --accent-soft: rgba(103, 232, 249, 0.10);
    --accent-line: rgba(103, 232, 249, 0.28);
    --violet: #a78bfa;  --violet-soft: rgba(167, 139, 250, 0.12);   /* 点缀紫 */
    --ok: #34d399;   --ok-soft: rgba(52, 211, 153, 0.12);
    --warn: #fbbf24; --warn-soft: rgba(251, 191, 36, 0.12);
    --danger: #fb7185; --danger-soft: rgba(251, 113, 133, 0.12);
    --radius: 14px;  --radius-sm: 9px;  --radius-xs: 7px;
    --font: "Inter", "SF Pro Text", -apple-system, BlinkMacSystemFont, "Segoe UI", …;
    --mono: ui-monospace, "SFMono-Regular", "Cascadia Code", "JetBrains Mono", Consolas, monospace;
}
```

### 硬性约定

1. **深色单主题**：`<meta name="color-scheme" content="dark">`、`theme-color #070b14`；
   不做浅色变体，不引入新的语义色（状态色只用 ok/warn/danger/violet 四组）。
2. **图标一律 SVG sprite**：页面顶部 `<svg class="sprite">` 里放 `<symbol id="i-xxx">`，
   使用处 `<svg class="icon"><use href="#i-xxx"></use></svg>`；24×24 viewBox、
   stroke 风格线性图标、圆角端点。已有 40+ 图标（grid/bot/server/chat/bell/shield/key/copy/
   plus/trash/search/eye/check/x/terminal/puzzle/refresh/snow…），优先复用，缺了再按同风格补。
3. **品牌形象**：企鹅吉祥物为内联 WebP base64（`--brand-mark` 256px / `--brand-hero` 大图），
   favicon 用 `data:image/svg+xml` 企鹅 emoji——登录页展示区 + 侧栏品牌位复用，不外链图片。
4. **组件形态**：卡片圆角 `--radius`、按钮 primary 用 `--accent-strong` 底 + `--accent-ink` 字、
   次按钮描边 `--line-strong`；输入框 `--input` 底 + 内嵌左侧图标（`.input.has-icon`）+ 右侧动作钮；
   表格行 hover 用 `--surface-2`；危险操作用 `--danger` 且**必须二次确认**。
5. **文案**：全中文、动词开头短句；状态词统一（"已保存/未保存/已启用/已禁用"）；
   字段描述先说"这是什么"再说"何时生效"。
6. **零依赖**：不引任何 CSS/JS 框架、不外链字体与图片；动效只用 transform/opacity 过渡。
7. **布局**：左侧分组导航（sidebar）+ 右侧内容卡片流；移动端折叠为顶栏汉堡菜单
   （参照 index.html 的 `#i-menu` 逻辑）。

## 添加一个配置项的完整流程（四处同步）

以 `bot.active-per-minute` 为例（真实先例，可直接参照）：

1. **读取点（通用）** `config/AgentConfigReader.java`：
   `public int botActivePerMinute() { return rawInt("bot.active-per-minute", 60); }`
2. **读取点（Spigot 实际运行）** `server/Spigot/src/main/java/agent/spigot/manager/ConfigManager.java`
   （独立类，不是 AgentConfigReader 子类！）：`plugin.getConfig().getInt("bot.active-per-minute", 60)`
3. **接口兜底** `provider/ConfigProvider.java` 加 default 方法；Spigot 的 `HuHoBotSpigot` 加 @Override 转发
4. **schema** `web/WebUiSchema.java`：
   ```java
   new FieldSpec("bot.active-per-minute", "Bot 主动消息每分钟上限", "number",
       "官方：认证 60（默认）；未认证调 30。超限发送会排队到下一分钟。")
   ```

字段类型：text / password / number / boolean（开关）/ select（options）/ list（多行每行一项）。
AdapterCommon（YamlConfig）与 Forge（ForgeConfigManager）也有独立构造点，改共享数据类时**每平台都要补**。

## 验证方法

- schema 冒烟：解析 `WebUiSchema.toJson()` 断言新字段存在；
- `tests/webui-memory-workbench.test.mjs`（node）跑 WebUI 行为测试；
- 改前端（非 schema）必须 jsdom 跑 + 真机浏览器移动视口过一遍（按钮点不动的 bug 全靠真机抓）。

## 截图与图像资产

界面截图放 `docs/screenshots/`；skill/文档内嵌小图用 base64 data URL 自包含：

```markdown
![示意](data:image/png;base64,iVBORw0KGgo=...)
```

大图（>100KB）不内嵌，用相对链接。
