package agent.events.commands;

import agent.HuHoBot;
import agent.chatlog.ChatLogBridge;
import agent.chatlog.ChatLogReply;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** 服务器公共聊天的只读查询命令（图片渲染，可翻页），与「查在线」同一视觉语言。 */
public class ChatLogCommands extends CommandSupport {
    private static final Pattern PLAYER_PATTERN = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    /** 尾部页码标记：#3 或 第3页 —— 显式标注，避免与「玩家名就是数字」产生歧义。 */
    private static final Pattern PAGE_SUFFIX = Pattern.compile("[\\s，,]*(?:#(\\d{1,3})|第(\\d{1,3})页)\\s*$");
    private static final int MAX_EXCLUDE_NAMES = 10;
    private static final int MAX_PATTERN_LENGTH = 200;

    public ChatLogCommands() { }

    @Commands(command = "聊天记录", describe = "查看服务器最近公共聊天（图片，可翻页）")
    public void recentChat(HuHoBot plugin, GroupMessageEvent event, String params) {
        Integer page = pageOrReply(plugin, event, params, "/聊天记录 [页码]");
        if (page == null) return;
        request(plugin, event, null, page);
    }

    @Commands(command = "玩家聊天", describe = "查看指定玩家最近的公共聊天（图片，可翻页）")
    public void playerChat(HuHoBot plugin, GroupMessageEvent event, String params) {
        String[] pieces = WHITESPACE.split(params.trim(), 2);
        String player = pieces.length > 0 ? pieces[0].trim() : "";
        if (!PLAYER_PATTERN.matcher(player).matches()) {
            reply(plugin, event, "用法：/玩家聊天 <玩家名> [页码]");
            return;
        }
        String rawPage = pieces.length > 1 ? pieces[1] : "";
        Integer page = pageOrReply(plugin, event, rawPage, "/玩家聊天 <玩家名> [页码]");
        if (page == null) return;
        request(plugin, event, player, page);
    }

    /**
     * 排除指定玩家的聊天记录。
     * 用法：/聊天记录排除 <玩家名1,玩家名2,...> [#页码]
     * 玩家名支持中英文逗号分隔（最多 10 个）；页码用 #2 或 第2页 标注，
     * 因此玩家名本身是数字（如「3」）也不会与页码混淆。
     */
    @Commands(command = "聊天记录排除", describe = "生成全服公共聊天记录图片，排除指定玩家（可多个，逗号分隔）")
    public void recentChatExcluding(HuHoBot plugin, GroupMessageEvent event, String params) {
        String usage = "/聊天记录排除 <玩家名1,玩家名2> [#页码]";
        Parsed parsed = stripPage(params);
        String body = parsed.body.replace('，', ',');
        if (body.isEmpty()) {
            reply(plugin, event, "用法：" + usage + "\n页码写成 #2 或 第2页（玩家名是数字时也不会和页码混淆）。");
            return;
        }
        List<String> names = new ArrayList<>();
        for (String raw : body.split(",")) {
            String name = raw.trim();
            if (name.isEmpty()) continue;
            if (!PLAYER_PATTERN.matcher(name).matches()) {
                reply(plugin, event, "玩家名「" + name + "」不合法（1~16 位字母/数字/下划线）。\n用法：" + usage);
                return;
            }
            if (names.size() >= MAX_EXCLUDE_NAMES) {
                reply(plugin, event, "一次最多排除 " + MAX_EXCLUDE_NAMES + " 名玩家。");
                return;
            }
            names.add(name);
        }
        if (names.isEmpty()) {
            reply(plugin, event, "用法：" + usage);
            return;
        }
        if (!ChatLogBridge.available()) {
            reply(plugin, event, "当前服务端未启用聊天记录图片（platform=spigot 时可用）。");
            return;
        }
        final ChatLogReply cb = replyHandler(plugin, event);
        boolean handled = ChatLogBridge.handleExclude(groupId(event), names, parsed.page, cb);
        if (!handled) reply(plugin, event, "当前版本不支持排除筛选，请升级服务端插件。");
    }

    /**
     * 正则高级筛选聊天记录。
     * 用法：/聊天记录高级 <正则> [#页码]
     * 支持 /正则/isms 包裹与标志位；变量：{玩家}{数字}{时间}{任意}。
     * 匹配目标为「玩家名: 消息」拼接文本。
     */
    @Commands(command = "聊天记录高级", describe = "用正则高级筛选聊天记录（支持变量与标志位，可翻页）")
    public void recentChatAdvanced(HuHoBot plugin, GroupMessageEvent event, String params) {
        String usage = "/聊天记录高级 <正则> [#页码]";
        Parsed parsed = stripPage(params);
        String raw = parsed.body;
        if (raw.isEmpty()) {
            reply(plugin, event,
                "用法：" + usage + "\n"
                + "示例：/聊天记录高级 交易|出售 #2\n"
                + "支持 /正则/i 包裹与变量 {玩家}{数字}{时间}{任意}，匹配「玩家名: 消息」。");
            return;
        }
        int flags = 0;
        String expr = raw;
        String label = raw;
        if (raw.length() > 2 && raw.startsWith("/")) {
            int close = raw.lastIndexOf('/');
            if (close > 0) {
                expr = raw.substring(1, close);
                String flagText = raw.substring(close + 1).trim();
                for (char c : flagText.toCharArray()) {
                    switch (c) {
                        case 'i': flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE; break;
                        case 's': flags |= Pattern.DOTALL; break;
                        case 'm': flags |= Pattern.MULTILINE; break;
                        default: break;
                    }
                }
            }
        }
        expr = expandVariables(expr);
        if (expr.length() > MAX_PATTERN_LENGTH) {
            reply(plugin, event, "正则过长（上限 " + MAX_PATTERN_LENGTH + " 字符）。");
            return;
        }
        Pattern pattern;
        try {
            pattern = Pattern.compile(expr, flags);
        } catch (PatternSyntaxException error) {
            String desc = error.getDescription() == null ? "语法错误" : error.getDescription();
            reply(plugin, event, "正则无效：" + desc + "（位置 " + error.getIndex() + "）\n用法：" + usage);
            return;
        }
        if (!ChatLogBridge.available()) {
            reply(plugin, event, "当前服务端未启用聊天记录图片（platform=spigot 时可用）。");
            return;
        }
        final ChatLogReply cb = replyHandler(plugin, event);
        boolean handled = ChatLogBridge.handleRegex(groupId(event), pattern, label, parsed.page, cb);
        if (!handled) reply(plugin, event, "当前版本不支持正则筛选，请升级服务端插件。");
    }

    /** 变量展开：把中文变量替换为等价正则片段（字面替换，不解释替换串转义）。 */
    private static String expandVariables(String expr) {
        String out = expr;
        out = out.replace("{玩家}", "[A-Za-z0-9_]{1,16}").replace("{player}", "[A-Za-z0-9_]{1,16}");
        out = out.replace("{数字}", "\\d+").replace("{number}", "\\d+");
        out = out.replace("{时间}", "\\d{1,2}:\\d{2}(?::\\d{2})?").replace("{time}", "\\d{1,2}:\\d{2}(?::\\d{2})?");
        out = out.replace("{任意}", ".+").replace("{any}", ".+");
        return out;
    }

    /** 解析尾部页码标记（#N / 第N页），返回剩余正文与页码。 */
    private static Parsed stripPage(String params) {
        String text = params == null ? "" : params.trim();
        java.util.regex.Matcher m = PAGE_SUFFIX.matcher(text);
        int page = 1;
        if (m.find()) {
            String num = m.group(1) != null ? m.group(1) : m.group(2);
            try {
                page = Integer.parseInt(num);
            } catch (NumberFormatException ignored) { page = 1; }
            text = text.substring(0, m.start()).trim();
        }
        if (page < 1 || page > 999) page = 1;
        return new Parsed(text, page);
    }

    private static final class Parsed {
        final String body;
        final int page;

        Parsed(String body, int page) {
            this.body = body;
            this.page = page;
        }
    }

    private Integer pageOrReply(HuHoBot plugin, GroupMessageEvent event, String raw, String usage) {
        String text = raw == null ? "" : raw.trim();
        Integer page = null;
        if (!text.isEmpty()) {
            try { page = Integer.parseInt(text); } catch (NumberFormatException ignored) { }
        } else {
            page = 1;
        }
        if (page == null || page < 1 || page > 999) {
            reply(plugin, event, "用法：" + usage);
            return null;
        }
        return page;
    }

    private ChatLogReply replyHandler(HuHoBot plugin, GroupMessageEvent event) {
        final HuHoBot pl = plugin;
        final GroupMessageEvent ev = event;
        return new ChatLogReply() {
            @Override
            public void image(byte[] png, String caption) { replyWithImgBytes(pl, ev, caption, png); }

            @Override
            public void text(String message) { reply(pl, ev, message); }

            @Override
            public void busy() { reply(pl, ev, "查询太频繁，请稍后再试。"); }

            @Override
            public void outOfRange(int pageNo, int totalPages) {
                reply(pl, ev, "页码超出范围：当前共 " + totalPages + " 页。");
            }

            @Override
            public void failed(String message) {
                pl.log_warning("聊天记录图片失败: " + message);
                reply(pl, ev, "聊天记录生成失败，请稍后再试。");
            }
        };
    }

    private void request(HuHoBot plugin, GroupMessageEvent event, String player, int page) {
        if (!ChatLogBridge.available()) {
            reply(plugin, event, "当前服务端未启用聊天记录图片（platform=spigot 时可用）。");
            return;
        }
        boolean handled = ChatLogBridge.handle(groupId(event), player, page, replyHandler(plugin, event));
        if (!handled) reply(plugin, event, "聊天记录功能未就绪，请稍后再试。");
    }
}
