package agent.web;

import com.alibaba.fastjson.JSON;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * WebUI 配置表单的字段与分节定义（Java 手写版，原 KT 语义 1:1）。
 */
public final class WebUiSchema {
    private WebUiSchema() { }

    /** 配置表单字段定义。 */
    public static final class FieldSpec {
        public final String path;
        public final String label;
        public final String type;
        public final String description;
        public final List<String> options;
        public final String placeholder;
        public final List<FieldSpec> fields;

        public FieldSpec(String path, String label, String type) {
            this(path, label, type, "", Collections.emptyList(), "", Collections.emptyList());
        }

        public FieldSpec(String path, String label, String type, String description) {
            this(path, label, type, description, Collections.emptyList(), "", Collections.emptyList());
        }

        public FieldSpec(String path, String label, String type, String description, String placeholder) {
            this(path, label, type, description, Collections.emptyList(), placeholder, Collections.emptyList());
        }

        public FieldSpec(String path, String label, String type, String description, List<String> options) {
            this(path, label, type, description, options, "", Collections.emptyList());
        }

        public FieldSpec(String path, String label, String type, String description, String placeholder, List<FieldSpec> fields) {
            this(path, label, type, description, Collections.emptyList(), placeholder, fields);
        }

        public FieldSpec(String path, String label, String type, String description,
                         List<String> options, String placeholder, List<FieldSpec> fields) {
            this.path = path;
            this.label = label;
            this.type = type;
            this.description = description == null ? "" : description;
            this.options = options == null ? Collections.emptyList() : options;
            this.placeholder = placeholder == null ? "" : placeholder;
            this.fields = fields == null ? Collections.emptyList() : fields;
        }

        public String getPath() { return path; }
        public String getLabel() { return label; }
        public String getType() { return type; }
        public String getDescription() { return description; }
        public List<String> getOptions() { return options; }
        public String getPlaceholder() { return placeholder; }
        public List<FieldSpec> getFields() { return fields; }
    }

    /** 配置表单分节定义。 */
    public static final class SectionSpec {
        public final String key;
        public final String title;
        public final String description;
        public final List<FieldSpec> fields;

        public SectionSpec(String key, String title, List<FieldSpec> fields) {
            this(key, title, "", fields);
        }

        public SectionSpec(String key, String title, String description, List<FieldSpec> fields) {
            this.key = key;
            this.title = title;
            this.description = description == null ? "" : description;
            this.fields = fields == null ? Collections.emptyList() : fields;
        }

        public String getKey() { return key; }
        public String getTitle() { return title; }
        public String getDescription() { return description; }
        public List<FieldSpec> getFields() { return fields; }
    }

    private static List<FieldSpec> fields(FieldSpec... specs) {
        return Arrays.asList(specs);
    }

    private static final List<FieldSpec> BOT_FIELDS = fields(
        new FieldSpec("bot.app-id", "AppID", "text", "QQ 开放平台机器人 AppID", "102123456"),
        new FieldSpec("bot.secret", "Secret", "password", "QQ 开放平台机器人密钥"),
        new FieldSpec("bot.name", "机器人名称", "text", "机器人显示的昵称"),
        new FieldSpec("bot.groups", "群列表", "list", "允许机器人工作的群 OpenID（每行一个）"),
        new FieldSpec("bot.suppress-console-output", "屏蔽 SDK 控制台输出", "boolean", "关闭 QQ Bot SDK 直接写入 System.out 的调试输出"),
        new FieldSpec("bot.auto-add-groups", "自动收录陌生群", "boolean", "收到未配置群的 QQ 消息时，自动把群 OpenID 写入群列表"),
        new FieldSpec("compatibility.server-mode", "调度兼容模式", "select", "auto 按运行期自动判断；hybrid 仅用于同时支持两种调度的杂交端",
            Arrays.asList("auto", "paper", "folia", "hybrid")),
        new FieldSpec("chat-log.enabled", "聊天记录图片", "boolean", "启用 /聊天记录 与 /玩家聊天；仅内存保留，不写入磁盘"),
        new FieldSpec("chat-log.page-size", "每页行数", "number", "超长消息占两行，实际条数会减少"),
        new FieldSpec("chat-log.max-length", "单条最大字符", "number", "超出部分在图片中省略"),
        new FieldSpec("chat-log.keep", "内存保留条数", "number", "30-5000"),
        new FieldSpec("chat-log.cooldown-seconds", "查询冷却秒数", "number", "同一群两次查询的最短间隔"),
        new FieldSpec("message.send-policy", "消息发送策略", "select", "auto 优先被动回复，额度耗尽才主动；active 始终主动",
            Arrays.asList("auto", "active")),
        new FieldSpec("message.passive-reply.enhanced-groups", "已确认50次额度的群", "list",
            "仅填机器人开发者在群内为群主/管理员的群OpenID；不是机器人账号的角色。未列出为5次，平台最终核验。"),
        new FieldSpec("bot.active-per-minute", "Bot 主动消息每分钟上限", "number",
            "官方：企业认证/个人身份证认证 60（默认）；未认证的机器人调为 30。超限发送会排队到下一分钟。"));

    private static final SectionSpec BOT_SECTION = new SectionSpec("bot", "QQ 机器人",
        "机器人的身份凭据与工作范围。首次部署可先留空，启动后用控制台或 WebUI 扫码自动填入 AppID 与 Secret。"
            + "群列表留空表示不限制；开启自动收录后，陌生群里的消息会把该群 OpenID 记进来。",
        BOT_FIELDS);

    private static final SectionSpec UPDATE_CHECK_SECTION = new SectionSpec("update-check", "版本更新",
        "启动时后台检查一次新版，/版本 命令会再检查一次。只认 GitHub 正式 Release，Pre-Release 不计入。",
        fields(
            new FieldSpec("update-check.enabled", "检查新版本", "boolean", "启动时后台检查一次，/版本 命令会再检查一次；只认 GitHub 正式 Release"),
            new FieldSpec("update-check.url", "自定义数据源", "text", "逗号分隔的 URL，可返回纯文本版本号或 JSON；留空使用内置数据源")));

    private static final SectionSpec PLACEHOLDER_API_SECTION = new SectionSpec("placeholder-api", "PlaceholderAPI",
        "装了就生效，没装也不影响。开启后配置里的 %占位符% 交给 PlaceholderAPI 解析，未安装时原样保留。",
        fields(
            new FieldSpec("placeholder-api.enabled", "启用占位符解析", "boolean",
                "安装 PlaceholderAPI 后，配置中的 %占位符% 交由它解析；未安装时原样保留")));

    private static final SectionSpec SERVER_SECTION = new SectionSpec("server", "服务器",
        "与本服务器身份相关的设置。服务器名称会出现在进服、退服、死亡等播报里；WebUI 端口与管理密码只在本机生效，修改后需重启。",
        fields(
            new FieldSpec("serverName", "服务器名称", "text", "查在线图片和游戏提示中的名称，支持 MiniMessage、§ 与 & 颜色码"),
            new FieldSpec("webui-port", "WebUI 端口", "number", "WebUI 管理界面端口，修改后需重启生效"),
            new FieldSpec("command-sender", "命令执行器", "select", "Hybrid=混合控制台；其他=模拟控制台",
                Arrays.asList("Hybrid", "Console"))));

    private static final SectionSpec CHAT_FORMAT_SECTION = new SectionSpec("chat-format", "聊天格式",
        "控制游戏与 QQ 群之间的聊天互通。触发前缀是常用手段：填 # 后只有以 # 开头的游戏消息才会被转发，可避免刷屏。",
        fields(
            new FieldSpec("chat-format.from-game", "游戏→群 格式", "text", "占位符：{name} {message}", "[游戏] {message}"),
            new FieldSpec("chat-format.from-group", "群→游戏 格式", "text",
                "占位符：{name} {message}；支持 MiniMessage（<gold>、<#FFAA00>）与 & 颜色码", "[QQ] {name}: {message}"),
            new FieldSpec("chat-format.post-chat", "转发游戏聊天", "boolean", "是否把游戏聊天转发到群"),
            new FieldSpec("chat-format.strip-colour-codes", "去掉颜色码", "boolean", "QQ Markdown 不支持颜色；转发前去掉 §/& 代码"),
            new FieldSpec("chat-format.start-with", "触发前缀", "text", "游戏消息必须以此前缀开头才转发；留空转发全部")));

    private static final SectionSpec PLAYER_EVENTS_SECTION = new SectionSpec("player-events", "玩家事件",
        "玩家进服、退服、死亡时自动发到 QQ 群的通知。死亡播报里的 {message} 是自动生成的中文死亡描述。",
        fields(
            new FieldSpec("player-events.join.enabled", "进服通知", "boolean", "玩家进服时在群内发送通知"),
            new FieldSpec("player-events.join.format", "进服格式", "text", "占位符：{name}", "[游戏] {name} 加入了服务器"),
            new FieldSpec("player-events.quit.enabled", "退服通知", "boolean", "玩家退服时在群内发送通知"),
            new FieldSpec("player-events.quit.format", "退服格式", "text", "占位符：{name}", "[游戏] {name} 离开了服务器"),
            new FieldSpec("player-events.death.enabled", "死亡播报", "boolean", "玩家死亡时在群内播报死亡描述"),
            new FieldSpec("player-events.death.format", "死亡播报格式", "text", "占位符：{name}、{message}（中文死亡描述）", "[游戏] {name} {message}"),
            new FieldSpec("player-events.death.use-plugin-message", "使用其它死亡信息插件文本", "boolean",
                "关闭时用内置的中文死亡描述；开启后读取其它死亡信息插件的原文"),
            new FieldSpec("player-events.broadcast.aggregate-window-seconds", "播报聚合窗口(秒)", "number",
                "窗口内的进服/退服/死亡播报合并为一条「服务器动态」发送，省主动消息额度；0=关闭聚合逐条即时发送",
                "5"),
            new FieldSpec("player-events.broadcast.aggregate-max-lines", "聚合最大行数", "number",
                "缓冲达到该行数立即发送，避免单条消息超长", "10")));

    private static final SectionSpec SERVER_NOTIFY_SECTION = new SectionSpec("server-notify", "服务器状态通知",
        "服务器关闭、重启完成、意外关闭时向 QQ 群发送提醒。重启和意外关闭只能在下次启动时判断，因此会在机器人连上 QQ 后补发。",
        fields(
            new FieldSpec("server-notify.enabled", "总开关", "boolean", "关闭后关机、重启、意外关闭通知都不发送"),
            new FieldSpec("server-notify.shutdown.enabled", "关机通知", "boolean", "服务器正常关闭时立即发送"),
            new FieldSpec("server-notify.shutdown.message", "关机消息", "text", "可用占位符：{server}、{platform}", "服务器已正常关闭"),
            new FieldSpec("server-notify.restart.enabled", "重启通知", "boolean", "服务器在判定窗口内重新启动时发送"),
            new FieldSpec("server-notify.restart.message", "重启消息", "text", "可用占位符：{server}、{platform}", "服务器已重启完成"),
            new FieldSpec("server-notify.crash.enabled", "意外关闭通知", "boolean", "上次运行未正常关闭时，下次启动并连上 QQ 后发送"),
            new FieldSpec("server-notify.crash.message", "意外关闭消息", "text", "可用占位符：{server}、{platform}",
                "服务器意外关闭（崩溃或被强制结束），请管理员检查控制台"),
            new FieldSpec("server-notify.restart-window", "重启判定窗口（秒）", "number", "上次正常关闭后多少秒内重新启动算作重启，建议 120-300"),
            new FieldSpec("server-notify.performance.enabled", "性能异常预警", "boolean", "持续低 TPS 或高内存占用时发预警，恢复后再通知"),
            new FieldSpec("server-notify.performance.tps-threshold", "TPS 阈值", "number", "连续低于此值时判定为性能异常"),
            new FieldSpec("server-notify.performance.memory-threshold", "内存阈值", "number", "已用堆内存占最大堆的比例，0–1，如 0.9")));

    private static final SectionSpec MARKDOWN_SECTION = new SectionSpec("markdown", "Markdown",
        "查在线等命令使用的卡片模板，放在插件 data/Markdown 文件夹里，可自行编辑排版与图片。",
        fields(
            new FieldSpec("markdown.queryOnline", "在线查询模板", "text", "Markdown 目录下的模板文件名", "online.md")));

    private static final SectionSpec MOTD_SECTION = new SectionSpec("motd", "MOTD",
        "群里查本服务器信息时返回的内容。IP 与端口用于实际探测在线状态，可留空只展示文本。",
        fields(
            new FieldSpec("motd.server-ip", "服务器 IP", "text", "用于 MOTD 查询显示的服务器地址", "127.0.0.1"),
            new FieldSpec("motd.server-port", "服务器端口", "number", "用于 MOTD 查询的端口"),
            new FieldSpec("motd.api", "MOTD API 地址", "text", "可选：自定义 MOTD 查询接口"),
            new FieldSpec("motd.text", "MOTD 文本", "textarea", "默认展示的 MOTD 内容"),
            new FieldSpec("motd.post-img", "发送图片", "boolean", "MOTD 结果附带图片"),
            new FieldSpec("motd.use-markdown", "使用 Markdown", "boolean", "MOTD 结果使用 Markdown 卡片")));

    private static final SectionSpec WHITELIST_SECTION = new SectionSpec("whitelist", "白名单命令",
        "绑定成功与解绑时自动执行的服务器命令。绑定后自动加白、解绑后自动移出；开启强制绑定时这两条不再执行。",
        fields(
            new FieldSpec("whitelist.add-command", "添加命令", "text", "占位符：{name}", "whitelist add {name}"),
            new FieldSpec("whitelist.del-command", "删除命令", "text", "占位符：{name}", "whitelist remove {name}")));

    private static final SectionSpec FILTER_SECTION = new SectionSpec("filter-regex", "正则过滤",
        "命中正则的片段会被替换成 *，适合屏蔽脏话、广告或不想同步的内容（每行一条正则）。",
        fields(
            new FieldSpec("filter-regex", "过滤正则列表", "list", "命中这些正则的消息会被替换为 *（每行一条）")));

    private static final SectionSpec ADMIN_SECTION = new SectionSpec("admin", "管理员",
        "谁能用加管理、执行命令等敏感指令。群主与群管理天然有权限，也可以在这里手动追加管理员 OpenID。",
        fields(
            new FieldSpec("admin.mode", "管理员模式", "select", "qq=仅群主/群管理；config=仅配置文件指定；both=两者皆可",
                Arrays.asList("both", "qq", "config")),
            new FieldSpec("admin.openids", "管理员 OpenID", "list", "配置文件指定的管理员 OpenID（每行一个）")));

    private static final SectionSpec FEATURES_SECTION = new SectionSpec("features", "功能",
        "整体功能开关。全量转发默认开启，关闭后只处理与本机器人直接相关的消息。",
        fields(
            new FieldSpec("features.full-amount", "全量转发", "boolean", "默认全量处理所有消息")));

    private static final SectionSpec MODERATION_SECTION = new SectionSpec("moderation", "消息管控与审核开关",
        "本地敏感词与黑名单等管控开关（审核 API 的地址与密钥在 AI 配置 ai.yml 中）。",
        fields(
            new FieldSpec("moderation.sensitive-words.ai-review", "AI 二次审核", "boolean", "先用本地词表，再让审核模型判断；网络失败不单独拦截"),
            new FieldSpec("moderation.sensitive-words.auto-recall", "违规消息自动撤回", "boolean", "尝试撤回违规入站消息；需群管理权限且受平台两分钟时限限制"),
            new FieldSpec("moderation.sensitive-words.allow-none", "完全无内置词表", "boolean",
                "默认关闭；打开后仅使用自定义词表，不能绕过平台审核或权限，风险由服主承担"),
            new FieldSpec("moderation.sensitive-words.notify-user", "命中后提示用户", "boolean", "默认关闭=只静默撤回；开启后撤回并 @ 提醒触发者"),
            new FieldSpec("moderation.blacklist", "QQ 成员黑名单", "list", "黑名单成员的 QQ OpenID（每行一个）；这是群成员黑名单，不是违禁词表"),
            new FieldSpec("moderation.block-messages", "忽略黑名单消息", "boolean", "直接忽略黑名单用户的消息，不转发也不触发命令")));

    private static final SectionSpec COMMANDS_SECTION = new SectionSpec("commands", "命令与 QQ 面板",
        "逐条控制命令是否可用、是否推送到 QQ 指令面板。面板最多 20 个位置，优先级数字越小越靠前。",
        fields(
            new FieldSpec("command-panel.show-admin-commands", "管理员命令对所有人显示", "boolean",
                "只影响 QQ 面板可见性；执行管理员命令时仍严格验证权限"),
            new FieldSpec("commands", "命令设置", "command-map", "启用控制能否执行；面板控制是否推送；优先级越小越先占用 20 个面板名额")));

    private static final SectionSpec CUSTOM_COMMANDS_SECTION = new SectionSpec("custom-commands", "自定义命令",
        "自己给机器人加指令：群友发送触发词，机器人代为执行对应的服务器命令。权限等级填 0 表示所有人可用。",
        fields(
            new FieldSpec("custom-commands", "自定义命令列表", "object-list",
                "配置机器人自定的命令（key=触发词，command=执行的服务器命令，permission=所需权限等级）",
                "",
                fields(
                    new FieldSpec("key", "触发词", "text"),
                    new FieldSpec("command", "执行命令", "text"),
                    new FieldSpec("permission", "权限等级", "number"),
                    new FieldSpec("pushMenu", "推送面板", "boolean", "是否同步到 QQ 命令面板")))));

    private static final SectionSpec BINDING_SECTION = new SectionSpec("binding", "绑定",
        "把 QQ 账号和 MC 玩家名关联起来，用于查背包与末影箱。开启强制绑定后，未绑定玩家进服务器会被踢出并拿到验证码。",
        fields(
            new FieldSpec("binding.max-bindings", "最多绑定账号数", "number",
                "一个 QQ 号最多可绑定的游戏账号数量，默认 1"),
            new FieldSpec("binding.require-game-verification", "游戏内验证", "boolean",
                "绑定时是否需要游戏内 /qqbind 验证；关闭时直接绑定无需游戏内操作"),
            new FieldSpec("binding.force-bind", "强制绑定", "boolean",
                "未绑定的玩家进服务器会被踢出并拿到 5 位验证码，必须先在 QQ 群执行 /绑定 <验证码> 才能进入"),
            new FieldSpec("binding.force-bind-groups", "强制绑定 QQ 群号", "list", "强制绑定提示里展示的 QQ 群号，可填多个"),
            new FieldSpec("binding.verify-exempt", "免验证名单", "list", "这些玩家无需 QQ 绑定即可进入服务器"),
            new FieldSpec("binding.member-check.enabled", "退群检查", "boolean", "定期检查绑定成员是否已退出配置群，退群后自动解绑"),
            new FieldSpec("binding.member-check.interval-minutes", "检查间隔（分钟）", "number", "退群检查的轮询间隔"),
            new FieldSpec("binding.member-check.notify-group", "退群通知", "boolean", "检测到成员退群时在群里通知"),
            new FieldSpec("binding.card.enabled", "我的绑定卡片", "boolean", "群友发送「我的绑定」时返回头像+角色列表+在线状态的图片")));

    private static final SectionSpec COMMAND_BLACKLIST_SECTION = new SectionSpec("command-blacklist", "命令黑名单",
        "禁止通过 /执行 运行的服务器命令，名单内的命令群里任何人都触发不了（每行一个，如 op、deop）。",
        fields(
            new FieldSpec("command-blacklist", "禁止执行的命令", "list",
                "禁止通过 /执行 运行的服务器命令（不区分大小写，每行一个，如 op、deop）")));

    private static final SectionSpec ONLINE_LIST_SECTION = new SectionSpec("online-list", "查在线图片",
        "查在线图片的布局、皮肤来源与名称样式。皮肤来源按顺序尝试，全部失败时用内置默认头像。",
        fields(
            new FieldSpec("online-list.enabled", "启用查在线", "boolean", "关闭后 /查在线 不再生成图片"),
            new FieldSpec("online-list.title", "图片标题", "text", "支持 MiniMessage、§ 与 & 颜色码"),
            new FieldSpec("online-list.page-size", "每页人数", "number", "超过时自动分页"),
            new FieldSpec("online-list.max-render-players", "单图最多绘制人数", "number", "超出名单以文字补充"),
            new FieldSpec("online-list.columns", "玩家列数", "number", "常用 1/2/3 列"),
            new FieldSpec("online-list.cooldown-seconds", "查询冷却秒数", "number", "同一群两次查询的最短间隔"),
            new FieldSpec("online-list.image-max-bytes", "单图最大字节", "number", "超过后自动压缩，默认 20971520"),
            new FieldSpec("online-list.address", "连接地址", "text", "图片中展示的服务器地址；留空不展示"),
            new FieldSpec("online-list.footer-text", "底部文字", "text", "图片底部展示的文字"),
            new FieldSpec("online-list.custom-lines", "自定义信息行", "list", "每行一条，支持 MiniMessage、§ 与 & 颜色码"),
            new FieldSpec("online-list.admin-permission", "管理员权限节点", "text", "留空时按 LuckPerms 组和 QQ 管理员自动判定"),
            new FieldSpec("online-list.display.prefix", "显示称号前缀", "boolean", "在玩家名前显示前缀"),
            new FieldSpec("online-list.display.suffix", "显示称号后缀", "boolean", "在玩家名后显示后缀"),
            new FieldSpec("online-list.display.admin-groups", "管理员组名", "list", "LuckPerms 组名，组内玩家按管理员金边卡片显示"),
            new FieldSpec("online-list.display.core-name", "核心别名", "text", "图片中显示的核心名称；留空自动探测"),
            new FieldSpec("online-list.display.prefix-format", "前缀模板", "text", "可用 {name} {display} {world} {ping} {server} {online} {max} 与 %PlaceholderAPI%"),
            new FieldSpec("online-list.display.suffix-format", "后缀模板", "text", "可用变量同上"),
            new FieldSpec("online-list.skin.enabled", "加载网络皮肤", "boolean", "关闭后用内置默认头像"),
            new FieldSpec("online-list.skin.offline-default-skins", "离线服只用内置皮肤", "boolean", "默认开启：离线服不请求皮肤站"),
            new FieldSpec("online-list.skin.timeout-ms", "皮肤请求超时（毫秒）", "number", "单个皮肤源的超时时间，失败自动回退"),
            new FieldSpec("online-list.skin.cache-size", "头像缓存容量", "number", "本地缓存的皮肤/头像数量"),
            new FieldSpec("online-list.skin.download-threads", "下载并发数", "number", "调低可减少低配机器瞬时负载"),
            new FieldSpec("online-list.skin.sources", "皮肤来源", "object-list", "按顺序尝试，失败后继续下一项",
                "",
                fields(
                    new FieldSpec("type", "来源类型", "select", "csl/mojang/ely/ashcon/crafatar/avatar",
                        Arrays.asList("csl", "mojang", "ely", "ashcon", "crafatar", "avatar")),
                    new FieldSpec("url", "查询 URL", "text", "支持 {name}、{uuid} 占位符"),
                    new FieldSpec("root", "纹理根地址", "text", "CSL 来源需要填写对应皮肤站根地址")))));

    private static final SectionSpec INVENTORY_SECTION = new SectionSpec("inventory", "背包图片",
        "自定义背包与末影箱图片的背景，图片文件放在插件 data/inventory/backgrounds/ 目录。",
        fields(
            new FieldSpec("inventory.render.custom-background.enabled", "启用自定义背景", "boolean", "关闭后使用内置背景"),
            new FieldSpec("inventory.render.custom-background.inventory-file", "背包背景文件", "text", "放在 data/inventory/backgrounds/ 下的文件名"),
            new FieldSpec("inventory.render.custom-background.ender-chest-file", "末影箱背景文件", "text", "留空时沿用背包背景"),
            new FieldSpec("inventory.render.custom-background.fit", "背景适配", "select", "cover 裁切铺满；stretch 拉伸到画布",
                Arrays.asList("cover", "stretch")),
            new FieldSpec("inventory.render.texture-pack", "背包图片材质包", "text", "data/inventory-textures/ 下的 zip/目录文件名")));

    private static final SectionSpec NETWORK_SECTION = new SectionSpec("network", "网络与运行",
        "代理、存储后端、语言与诊断日志。代理对 AI 请求、搜索、TTS 与更新检查共用；修改后需重启。",
        fields(
            new FieldSpec("network.proxy.enabled", "启用代理", "boolean", "启用后所有插件网络请求走同一代理"),
            new FieldSpec("network.proxy.type", "代理类型", "select", "http 或 socks/socks5",
                Arrays.asList("http", "socks", "socks5")),
            new FieldSpec("network.proxy.host", "代理主机", "text", "代理 IP 或域名"),
            new FieldSpec("network.proxy.port", "代理端口", "number", "1–65535"),
            new FieldSpec("storage.type", "状态存储", "select", "sqlite=优先从 SQLite 读取（INI 仍写盘）；其它值使用 INI 文件",
                Arrays.asList("sqlite", "ini")),
            new FieldSpec("language", "消息语言", "select", "插件消息语言", Arrays.asList("zh_CN", "en_US")),
            new FieldSpec("debug", "诊断日志", "boolean", "输出额外诊断信息；排障后建议关闭"),
            new FieldSpec("proxy-bridge.enabled", "代理端桥接", "boolean", "使用 Velocity/BungeeCord 代理端时开启互通")));

    private static final SectionSpec JOIN_APPROVE_SECTION = new SectionSpec("join-approve", "入群审批",
        "自动处理入群申请。策略按顺序匹配，第一条命中的生效；都不命中则留给人工审批。",
        fields(
            new FieldSpec("join-approve.enabled", "启用自动审批", "boolean", "关闭时不自动处理入群申请"),
            new FieldSpec("join-approve.interval-seconds", "轮询间隔（秒）", "number", "间隔过小可能触发平台频控"),
            new FieldSpec("join-approve.strategies", "审批策略", "object-list", "按顺序匹配，第一条命中的生效",
                "",
                fields(
                    new FieldSpec("name", "策略名", "text"),
                    new FieldSpec("mode", "动作", "select", "allow=通过；deny=拒绝", Arrays.asList("allow", "deny")),
                    new FieldSpec("openids", "申请人 OpenID", "list", "留空对所有申请人生效"),
                    new FieldSpec("reject-reason", "拒绝理由", "text", "mode=deny 时展示给申请人")))));

    private static final SectionSpec REMOTE_MANAGEMENT_SECTION = new SectionSpec("remote-management", "独立多服务器管理",
        "与 WebPanel 独立。只有本地明确允许的服务、读取、写入、同步功能可以被调用；远程不能修改本节。默认关闭。",
        fields(
            new FieldSpec("remote-management.enabled", "启用独立管理", "boolean"),
            new FieldSpec("remote-management.services.primary.enabled", "允许此服务", "boolean"),
            new FieldSpec("remote-management.services.primary.base-url", "公共服务 HTTPS 地址", "text"),
            new FieldSpec("remote-management.services.primary.server-key", "服务器专属密钥", "password"),
            new FieldSpec("remote-management.services.primary.permissions.read", "允许读取", "list",
                "status / players / inventory / logs / chat / config / qq / backups；每行一个"),
            new FieldSpec("remote-management.services.primary.permissions.write", "允许写入", "list",
                "config / commands / qq / backups；默认不允许"),
            new FieldSpec("remote-management.services.primary.permissions.sync", "允许主动同步", "list",
                "status / performance / players / chat；与读取权限独立"),
            new FieldSpec("remote-management.services.primary.config-paths", "允许修改的配置路径", "list",
                "逐项允许，或 online-list.* 一类前缀；不支持全局 *。本节始终禁止远程修改。"),
            new FieldSpec("remote-management.services.primary.command-allowlist", "允许执行的指令名", "list",
                "只允许单条指令；不支持通配符或多行"),
            new FieldSpec("remote-management.services.primary.temporary-login.username", "临时链接用户名", "text"),
            new FieldSpec("remote-management.services.primary.temporary-login.password", "临时链接密码", "password",
                "至少 12 位，仅在明确启用临时访问时使用")));

    private static final SectionSpec WEBPANEL_SECTION = new SectionSpec("webpanel", "WebPanel",
        "用于 /hb webpanel 生成在线配置页面。Base URL 留空时使用默认值；链接中的 ID 等同于配置文件访问凭证，请勿公开。",
        fields(
            new FieldSpec("webpanel.base-url", "WebPanel Base URL", "text",
                "在线面板根地址，需指向 Cloudflare Worker 的根路径；留空使用默认值",
                "https://webpanel.huhobot.dpdns.org/")));

    private static final SectionSpec DAILY_REPORT_SECTION = new SectionSpec("daily-report", "每日群报",
        "每天到设定时间向所有配置群推送过去 24 小时的在线峰值、均值、当前在线、TPS、内存与运行时长。",
        fields(
            new FieldSpec("daily-report.enabled", "启用每日群报", "boolean", "关闭后不再推送"),
            new FieldSpec("daily-report.time", "发送时间", "text", "24 小时制 HH:mm，例如 08:00", "08:00")));

    /** 全部配置分节，按此顺序渲染。 */
    public static final List<SectionSpec> SECTIONS = Collections.unmodifiableList(Arrays.asList(
        BOT_SECTION,
        SERVER_SECTION,
        ONLINE_LIST_SECTION,
        INVENTORY_SECTION,
        CHAT_FORMAT_SECTION,
        PLAYER_EVENTS_SECTION,
        SERVER_NOTIFY_SECTION,
        MARKDOWN_SECTION,
        MOTD_SECTION,
        WHITELIST_SECTION,
        FILTER_SECTION,
        ADMIN_SECTION,
        FEATURES_SECTION,
        MODERATION_SECTION,
        NETWORK_SECTION,
        JOIN_APPROVE_SECTION,
        COMMANDS_SECTION,
        CUSTOM_COMMANDS_SECTION,
        BINDING_SECTION,
        COMMAND_BLACKLIST_SECTION,
        WEBPANEL_SECTION,
        REMOTE_MANAGEMENT_SECTION,
        DAILY_REPORT_SECTION,
        UPDATE_CHECK_SECTION,
        PLACEHOLDER_API_SECTION));

    /** 序列化为前端可用的 JSON（sections 数组）。 */
    public static String toJson() {
        return JSON.toJSONString(SECTIONS);
    }
}
