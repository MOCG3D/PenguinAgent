package agent.events;

import agent.HuHoBot;
import agent.NicknameManager;
import agent.QClient;
import agent.ai.ChatAiManager;
import agent.datapack.BindingInfo;
import agent.state.CommandRepositories;
import io.github.kloping.qqbot.impl.ListenerHost;

/**
 * QQ 单聊（C2C）消息事件入口。
 *
 * 与 {@link GroupMessageHandler} 的差别：
 * <ul>
 *   <li>没有群限制（bot.groups / isAllowedGroup），任何人都可以私聊机器人；</li>
 *   <li>不需要 @机器人 才触发——私聊本身就是对机器人说话；</li>
 *   <li>内置命令集与群聊共用一套 {@link agent.events.commands.BaseCommand}，
 *       通过 {@link #dispatchC2c} 独立分发（BaseCommand 依赖 GroupMessageEvent，
 *       因此单聊侧只暴露不依赖群事件的能力：帮助 / 绑定 / 记忆 / AI 对话）；</li>
 *   <li>转发目标是用户而非群。</li>
 * </ul>
 *
 * 需要在 QQ 开放平台后台为机器人开启「单聊」场景；Intents 已由
 * {@link QClient} 订阅 {@code GROUP_AND_C2C_EVENT}。
 */
public class C2cMessageHandler extends ListenerHost {
    /** 单聊虚拟群键前缀：复用群级配置（命令开关/全量转发）时区分场景。 */
    public static final String C2C_KEY_PREFIX = "c2c:";

    private final HuHoBot plugin;

    public C2cMessageHandler(HuHoBot plugin) {
        this.plugin = plugin;
    }

    /** 单聊消息入口：由 QClient 的 SDK 事件适配器调用。 */
    public void onC2cMessage(String userOpenId, String userName, String content, String messageId) {
        if (content == null || content.trim().isEmpty()) return;
        final String uid = userOpenId == null ? "" : userOpenId.trim();
        final String nick = (userName == null || userName.trim().isEmpty()) ? "QQ用户" : userName.trim();
        final String text = content.trim();

        // 昵称缓存（供 AI/绑定识别）
        if (!uid.isEmpty() && !"QQ用户".equals(nick) && NicknameManager.put(nick, uid)) {
            NicknameManager.save();
        }

        // 黑名单：直接忽略
        if (plugin.isBlacklistBlockMessages() && !uid.isEmpty()
            && plugin.getBlacklistOpenIds().contains(uid)) {
            return;
        }

        // 单聊被动窗口（受 QQ 频控：单聊 60 分钟 4 条被动）
        QClient.noteInbound(C2C_KEY_PREFIX + uid, messageId == null ? "" : messageId);

        // 敏感词审核
        agent.events.commands.SensitiveFilter.SensitiveAuditResult moderation = plugin.audit(text);
        if (moderation.isBlocked()) {
            plugin.log_warning("已拦截一条 QQ 单聊违规消息（openid=" + uid
                + "，命中=" + moderation.matchedWords.size() + " 条"
                + (moderation.aiBlocked ? "，AI复核" : "") + "）");
            if (plugin.isModerationNotifyUserEnabled()) {
                reply(uid, "你的消息包含违规内容，已被拦截。");
            }
            return;
        }

        // 记忆命令（与群聊同一套语义）
        if (handleMemory(text, uid)) return;

        // 内置单聊命令
        if (dispatchC2c(text, uid, nick)) return;

        // 聊天 AI：私聊无需 @，直接触发
        if (plugin.getChatAiEnabled()) {
            final String replyTarget = uid;
            try {
                boolean handled = ChatAiManager.handle(
                    plugin, C2C_KEY_PREFIX + replyTarget,
                    replyTarget, nick, text,
                    reply -> {
                        reply(replyTarget, reply);
                        return kotlin.Unit.INSTANCE;
                    });
                if (handled) return;
            } catch (Throwable t) {
                plugin.log_warning("单聊 AI 处理失败: " + t.getMessage());
            }
        }

        // 兜底：原样转发到游戏（不落群日志）
        if (!text.isEmpty()) {
            plugin.broadcastMessage("[QQ私聊] " + nick + ": " + text);
        }
    }

    /** 单聊内置命令分发。返回 true 表示已消费。 */
    private boolean dispatchC2c(String text, String uid, String nick) {
        if (!text.startsWith("/")) return false;
        String body = text.substring(1).trim();

        // /帮助 —— 复用群聊帮助（不含群管命令）
        if ("帮助".equals(body) || "help".equalsIgnoreCase(body)) {
            reply(uid, buildC2cHelp());
            return true;
        }
        // /我的绑定
        if ("我的绑定".equals(body)) {
            BindingInfo binding = CommandRepositories.bindings.getBinding(uid);
            String currentName = (binding == null || binding.getPlayerNames().isEmpty())
                ? "" : binding.getPlayerNames().get(0);
            if (currentName.isEmpty()) {
                reply(uid, "你还没有绑定游戏角色，发送 /绑定 <角色名> 即可绑定。");
            } else {
                reply(uid, "你当前绑定的角色：" + currentName);
            }
            return true;
        }
        // /绑定 <角色名>
        if (body.startsWith("绑定 ") || body.startsWith("绑定")) {
            String name = body.length() > 2 ? body.substring(2).trim() : "";
            if (name.isEmpty()) {
                reply(uid, "用法：/绑定 <角色名>");
                return true;
            }
            try {
                agent.state.BindResult result = CommandRepositories.bindings.addBinding(uid, name);
                if (result == agent.state.BindResult.SUCCESS || result == agent.state.BindResult.ALREADY_BOUND) {
                    NicknameManager.put(nick, uid);
                    reply(uid, "绑定成功，当前角色：" + name);
                } else if (result == agent.state.BindResult.PLAYER_TAKEN) {
                    reply(uid, "该角色已被其他用户绑定。");
                } else if (result == agent.state.BindResult.LIMIT_REACHED) {
                    reply(uid, "绑定数量已达上限。");
                } else {
                    reply(uid, "角色名无效，请检查后重试。");
                }
            } catch (Throwable t) {
                plugin.log_warning("单聊绑定失败: " + t.getMessage());
                reply(uid, "绑定失败，请稍后再试。");
            }
            return true;
        }
        // /解绑
        if ("解绑".equals(body)) {
            BindingInfo binding = CommandRepositories.bindings.getBinding(uid);
            boolean hasBinding = binding != null && !binding.getPlayerNames().isEmpty();
            if (!hasBinding) {
                reply(uid, "你还没有绑定角色。");
                return true;
            }
            try {
                if (CommandRepositories.bindings.removeBinding(uid)) {
                    reply(uid, "已解除绑定。");
                } else {
                    reply(uid, "解绑失败，请稍后再试。");
                }
            } catch (Throwable t) {
                plugin.log_warning("单聊解绑失败: " + t.getMessage());
                reply(uid, "解绑失败，请稍后再试。");
            }
            return true;
        }
        // /清除记忆 / /清空记忆 等记忆清空
        if ("记忆清空".equals(body)) {
            if (plugin.getAgentMemoryGraphEnabled()) {
                agent.ai.MemoryTools.forgetAll(plugin, C2C_KEY_PREFIX + uid);
                reply(uid, "已清空你的记忆。");
            } else {
                reply(uid, "记忆功能未启用。");
            }
            return true;
        }
        return false;
    }

    /** 记忆命令（添加/查看/删除），与群聊语义一致。 */
    private boolean handleMemory(String text, String uid) {
        if (!plugin.getAgentMemoryGraphEnabled()) return false;
        if (!text.startsWith("记忆")) return false;

        final String bank = c2cBank(uid);
        if ("记忆".equals(text) || text.startsWith("记忆 ")) {
            String pageArg = text.length() > 2 ? text.substring(2).trim() : "1";
            int page = 1;
            try { page = Integer.parseInt(pageArg); } catch (NumberFormatException ignored) { }
            try {
                java.util.List<agent.ai.MemoryGraph.Node> all =
                    agent.ai.MemoryTools.graph(plugin, bank).all();
                if (all.isEmpty()) {
                    reply(uid, "你还没有任何记忆。");
                    return true;
                }
                final int pageSize = 10;
                int totalPages = (all.size() + pageSize - 1) / pageSize;
                int current = Math.min(Math.max(page, 1), totalPages);
                StringBuilder sb = new StringBuilder("你的记忆（第 ").append(current).append('/')
                    .append(totalPages).append(" 页，共 ").append(all.size()).append(" 条）：\n");
                int start = (current - 1) * pageSize;
                for (int i = start; i < Math.min(start + pageSize, all.size()); i++) {
                    agent.ai.MemoryGraph.Node node = all.get(i);
                    sb.append("- ").append(node.title).append("：").append(node.body).append('\n');
                }
                if (current < totalPages) sb.append("发送「记忆 ").append(current + 1).append("」查看下一页");
                reply(uid, sb.toString().replaceAll("\\s+$", ""));
            } catch (Throwable t) {
                plugin.log_warning("单聊记忆查看失败: " + t.getMessage());
                reply(uid, "查看失败，请稍后再试。");
            }
            return true;
        }
        if (text.startsWith("记忆添加 ")) {
            String body = text.substring(5).trim();
            if (body.isEmpty()) { reply(uid, "用法：记忆添加 <内容>"); return true; }
            try {
                agent.ai.MemoryTools.graph(plugin, bank).create(body, body, java.util.Collections.emptyList());
                reply(uid, "已记住：" + body);
            } catch (Throwable t) {
                plugin.log_warning("单聊记忆添加失败: " + t.getMessage());
                reply(uid, "记忆失败，请稍后再试。");
            }
            return true;
        }
        if ("记忆删除".equals(text) || text.startsWith("记忆删除 ")) {
            String key = text.length() > 4 ? text.substring(4).trim() : "";
            if (key.isEmpty()) { reply(uid, "用法：记忆删除 <标题或内容>"); return true; }
            try {
                agent.ai.MemoryGraph graph = agent.ai.MemoryTools.graph(plugin, bank);
                String matchedId = null;
                for (agent.ai.MemoryGraph.Node node : graph.all()) {
                    if (key.equals(node.title) || key.equals(node.body)) { matchedId = node.id; break; }
                }
                if (matchedId == null) {
                    for (agent.ai.MemoryGraph.Node node : graph.all()) {
                        if (node.title != null && node.title.contains(key)) { matchedId = node.id; break; }
                        if (node.body != null && node.body.contains(key)) { matchedId = node.id; break; }
                    }
                }
                boolean removed = matchedId != null && graph.remove(matchedId);
                reply(uid, removed ? "已删除记忆：" + key : "没有找到匹配的记忆。");
            } catch (Throwable t) {
                plugin.log_warning("单聊记忆删除失败: " + t.getMessage());
                reply(uid, "删除失败，请稍后再试。");
            }
            return true;
        }
        if ("记忆清空".equals(text)) {
            try {
                agent.ai.MemoryTools.forgetAll(plugin, bank);
                reply(uid, "已清空你的记忆。");
            } catch (Throwable t) {
                plugin.log_warning("单聊记忆清空失败: " + t.getMessage());
                reply(uid, "清空失败，请稍后再试。");
            }
            return true;
        }
        return false;
    }

    /**
     * 单聊记忆库名：bank 校验只允许 [A-Za-z0-9_-]{1,32}，
     * openId 可能超出长度或含其他字符，用 MD5 派生 16 位十六进制稳定短名。
     */
    private static String c2cBank(String uid) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(("c2c:" + uid).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return "c2c-" + hex;
        } catch (java.security.NoSuchAlgorithmException e) {
            String fallback = "c2c-" + String.valueOf(uid.hashCode());
            return fallback.length() > 32 ? fallback.substring(0, 32) : fallback;
        }
    }

    private String buildC2cHelp() {
        return "可用命令：\n"
            + "/绑定 <角色名>  绑定游戏角色\n"
            + "/我的绑定  查看当前绑定角色\n"
            + "/解绑  解除角色绑定\n"
            + "/记忆 [页码]  查看记忆\n"
            + "/记忆添加 <内容>  记住一件事\n"
            + "/记忆删除 <内容>  删除一条记忆\n"
            + "/记忆清空  清空全部记忆\n"
            + "直接发送文字即可与 AI 对话。";
    }

    /** 发送单聊消息（走 QClient，受被动窗口与频控约束）。 */
    private void reply(String uid, String text) {
        QClient.sendTextToC2c(uid, text);
    }
}