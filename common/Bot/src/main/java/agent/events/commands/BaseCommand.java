package agent.events.commands;

import agent.HuHoBot;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;

/**
 * 指令处理基类（Java 手写版）。
 *
 * 子类通过 @Commands 注解声明指令处理方法；handleMessage 分发：
 * 1. 去掉 @提及（<@id> 与 <@!id>）；
 * 2. 去掉前导 / 后优先匹配内置指令；
 * 3. 未命中时把 /test 路由到 执行/管理员执行。
 *
 * 方法签名约定（按需取前几个参数，顺序固定）：
 *   (api: HuHoBot, message: GroupMessageEvent, params: String)
 * 方法可为普通函数或 suspend 函数（末位 Continuation）。
 */
public abstract class BaseCommand {

    public enum DispatchResult { NOT_HANDLED, HANDLED, CUSTOM_COMMAND }

    private static final Map<String, RegisteredCommand> ALL_REGISTERED_COMMANDS = new ConcurrentHashMap<>();
    /** 入站 @ 兼容官方新格式 &lt;qqbot-at-user id="…" /&gt; 与旧格式 &lt;@id&gt;。 */
    private static final Pattern MENTION = Pattern.compile("<qqbot-at-user\\s+id=\"[^\"]+\"\\s*/>|<@!?[^>]+>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    public static List<RegisteredCommand> allCommands() {
        List<RegisteredCommand> out = new ArrayList<>(ALL_REGISTERED_COMMANDS.values());
        out.sort(Comparator.comparing(c -> c.command));
        return out;
    }

    private static final class CommandHandler {
        final RegisteredCommand metadata;
        final Method method;

        CommandHandler(RegisteredCommand metadata, Method method) {
            this.metadata = metadata;
            this.method = method;
        }
    }

    // 指令名 -> 指令元数据及处理方法
    private final Map<String, CommandHandler> commandMap = new LinkedHashMap<>();

    protected BaseCommand() {
        // 反射扫描本类所有带 @Commands 注解的 public 方法
        for (Method method : getClass().getMethods()) {
            Commands annotation = method.getAnnotation(Commands.class);
            if (annotation == null) continue;
            String command = annotation.command().trim();
            if (command.isEmpty()) {
                throw new IllegalArgumentException("指令方法 " + method.getName() + " 的 command 不能为空");
            }
            commandMap.put(command, new CommandHandler(
                new RegisteredCommand(command, annotation.describe().trim(), annotation.onlyAdmin()),
                method));
        }
        for (CommandHandler handler : commandMap.values()) {
            ALL_REGISTERED_COMMANDS.put(handler.metadata.command, handler.metadata);
        }
    }

    /** 返回本处理器实际扫描并注册成功的指令元数据。 */
    public List<RegisteredCommand> registeredCommands() {
        List<RegisteredCommand> out = new ArrayList<>();
        for (CommandHandler handler : commandMap.values()) out.add(handler.metadata);
        out.sort(Comparator.comparing(c -> c.command));
        return out;
    }

    /** 处理群消息，返回消息是否被消费。 */
    public DispatchResult handleMessage(HuHoBot plugin, GroupMessageEvent event, boolean allowCustomFallback) {
        // 网关未就绪（停服中/热重载中/断线中）：不再处理指令，避免向已禁用插件注册调度任务导致 IllegalPluginAccessException
        if (!agent.QClient.isReady()) {
            plugin.log_info("QQ 网关未就绪，忽略来自群聊的指令处理请求");
            return DispatchResult.HANDLED;
        }
        String content = getRawContent(event);
        if (content == null) return DispatchResult.NOT_HANDLED;
        // 去掉 @提及，保留前导 / 以便识别自定义命令快捷方式
        String mentionStripped = MENTION.matcher(content).replaceAll("").trim();
        boolean isSlashCommand = mentionStripped.startsWith("/");
        String cleaned = isSlashCommand ? stripLeading(mentionStripped, '/').trim() : mentionStripped;
        // 命令映射/切换：把映射名/切换名规范为原名；被切换掉的原名直接拒绝
        if (!cleaned.isEmpty()) {
            String firstWord = WHITESPACE.split(cleaned, 2)[0];
            String resolved = agent.state.CommandMappingStore.resolve(firstWord);
            if (resolved == null) {
                String groupId = getGroupId(event);
                String alias = agent.state.CommandMappingStore.aliasOf(firstWord);
                if (groupId != null && !groupId.trim().isEmpty()) {
                    agent.QClient.sendTextToGroup(groupId,
                        "命令 /" + firstWord + " 已切换为 /" + alias + "，请使用新命令");
                }
                return DispatchResult.HANDLED;
            } else if (!resolved.equals(firstWord)) {
                cleaned = resolved + cleaned.substring(firstWord.length());
            }
        }
        // 按指令名长度降序匹配，避免短指令抢先（如 "发" 抢走 "发信息"）
        List<String> names = new ArrayList<>(commandMap.keySet());
        names.sort((a, b) -> Integer.compare(b.length(), a.length()));
        for (String command : names) {
            if (cleaned.equalsIgnoreCase(command) || startsWithWord(cleaned, command)) {
                String groupId = getGroupId(event);
                Boolean enabled = plugin.getCommandList(groupId).get(command);
                if (Boolean.FALSE.equals(enabled)) {
                    agent.QClient.sendTextToGroup(groupId, agent.messages.Messages.t("command.disabled"));
                    return DispatchResult.HANDLED;
                }
                // 权限组：组成员仅可用组内开放的命令
                String groupMemberOpenId = getSenderOpenId(event);
                if (Boolean.FALSE.equals(agent.state.PermissionGroupsStore.commandAllowed(groupMemberOpenId, command))) {
                    agent.QClient.sendTextToGroup(groupId, agent.messages.Messages.t("command.no-permission-group"));
                    return DispatchResult.HANDLED;
                }
                CommandHandler handler = commandMap.get(command);
                if (handler != null && handler.metadata.onlyAdmin) {
                    boolean isAdmin = CommandSupport.checkAdmin(plugin, event);
                    if (!isAdmin) {
                        agent.QClient.sendTextToGroup(groupId, agent.messages.Messages.t("command.no-admin"));
                        return DispatchResult.HANDLED;
                    }
                }
                String params = cleaned.substring(command.length()).trim();
                // 命令使用量统计（供指令面板按使用量排序）
                try { agent.state.CommandUsageTracker.record(getGroupId(event), command); } catch (Throwable ignored) { }
                invokeMethod(plugin, event, handler.method, params);
                return DispatchResult.HANDLED;
            }
        }
        if (isSlashCommand && allowCustomFallback) {
            return handleCustomCommandShortcut(plugin, event, mentionStripped);
        }
        return DispatchResult.NOT_HANDLED;
    }

    public DispatchResult handleMessage(HuHoBot plugin, GroupMessageEvent event) {
        return handleMessage(plugin, event, true);
    }

    /** 将 /test 快捷写法转发到现有的 执行 test 或 管理员执行 test 处理器。 */
    private DispatchResult handleCustomCommandShortcut(HuHoBot plugin, GroupMessageEvent event, String content) {
        String invocation = content.startsWith("/") ? content.substring(1) : content;
        invocation = invocation.trim();
        String[] parts = WHITESPACE.split(invocation, 2);
        String key = parts.length > 0 ? parts[0] : "";
        agent.provider.CustomCommandDetail customCommand = CustomCommandRegistry.find(key);
        if (customCommand == null) {
            agent.QClient.sendTextToGroup(getGroupId(event), "未找到该命令");
            return DispatchResult.HANDLED;
        }
        String targetCommand = customCommand.getPermission() > 0 ? "管理员执行" : "执行";
        CommandHandler handler = commandMap.get(targetCommand);
        if (handler == null) return DispatchResult.NOT_HANDLED;
        String groupId = getGroupId(event);
        Boolean enabled = plugin.getCommandList(groupId).get(targetCommand);
        if (Boolean.FALSE.equals(enabled)) {
            agent.QClient.sendTextToGroup(groupId, "此命令已被管理员关闭");
            return DispatchResult.HANDLED;
        }
        invokeMethod(plugin, event, handler.method, invocation);
        return DispatchResult.CUSTOM_COMMAND;
    }

    /** 通过反射调用指令方法，自动适配参数数量与 suspend 特性。 */
    private void invokeMethod(HuHoBot plugin, GroupMessageEvent event, Method method, String params) {
        Class<?>[] parameterTypes = method.getParameterTypes();
        boolean isSuspend = parameterTypes.length > 0
            && parameterTypes[parameterTypes.length - 1] == Continuation.class;
        // 构造真实参数（不含 Continuation），按签名约定最多支持 (api, message, params)
        int argCount = method.getParameterCount() - (isSuspend ? 1 : 0);
        Object[] args;
        switch (argCount) {
            case 3: args = new Object[]{ plugin, event, params }; break;
            case 2: args = new Object[]{ event, params }; break;
            case 1: args = new Object[]{ event }; break;
            case 0: args = new Object[0]; break;
            default:
                plugin.log_error("指令方法 " + method.getName() + " 参数数量(" + method.getParameterCount()
                    + ")不受支持,最多支持 (api, message, params)");
                return;
        }
        try {
            if (isSuspend) {
                @SuppressWarnings({"rawtypes", "unchecked"})
                Continuation continuation = new Continuation() {
                    @Override
                    public CoroutineContext getContext() { return EmptyCoroutineContext.INSTANCE; }

                    @Override
                    public void resumeWith(Object result) { }
                };
                Object[] fullArgs = new Object[args.length + 1];
                System.arraycopy(args, 0, fullArgs, 0, args.length);
                fullArgs[args.length] = continuation;
                method.invoke(this, fullArgs);
            } else {
                method.invoke(this, args);
            }
        } catch (InvocationTargetException e) {
            Throwable target = e.getTargetException();
            if (target instanceof StackOverflowError) {
                plugin.log_error("指令方法 " + method.getName() + " 发生 StackOverflowError（疑似无限递归），已安全拦截");
            } else {
                plugin.log_error("指令方法 " + method.getName() + " 执行异常: " + target);
            }
        } catch (Exception e) {
            plugin.log_error("指令方法 " + method.getName() + " 调用失败: " + e);
        }
    }

    private static String getRawContent(GroupMessageEvent event) {
        try { return event.getRawMessage().getContent(); } catch (Throwable t) { return null; }
    }

    private static String getGroupId(GroupMessageEvent event) {
        try {
            String oid = event.getGroupOpenId();
            if (oid != null && !oid.isEmpty()) return oid;
        } catch (Throwable ignored) { }
        try { return event.getGroupId(); } catch (Throwable ignored) { }
        return null;
    }

    private static String getSenderOpenId(GroupMessageEvent event) {
        try {
            if (event.getSender() != null) {
                String openid = event.getSender().getOpenid();
                if (openid != null && !openid.isEmpty()) return openid;
                String id = event.getSender().getId();
                if (id != null) return id;
            }
        } catch (Throwable ignored) { }
        return "";
    }

    private static String stripLeading(String value, char c) {
        int start = 0;
        while (start < value.length() && value.charAt(start) == c) start++;
        return start > 0 ? value.substring(start) : value;
    }

    private static boolean startsWithWord(String text, String command) {
        if (!text.regionMatches(true, 0, command, 0, command.length())) return false;
        if (text.length() == command.length()) return true;
        return text.charAt(command.length()) == ' ';
    }
}
