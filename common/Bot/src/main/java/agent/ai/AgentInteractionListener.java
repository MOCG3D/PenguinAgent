package agent.ai;

import agent.InteractionOutcome;
import agent.events.commands.UnbindConfirmation;
import agent.provider.BotShared;
import io.github.kloping.qqbot.api.event.InterActionEvent;
import io.github.kloping.qqbot.impl.ListenerHost;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;

/** 把 QQ 消息按钮的交互（INTERACTION_CREATE）转交给 AgentManager 与解绑确认流程。 */
public class AgentInteractionListener extends ListenerHost {

    @EventReceiver
    public void onInterAction(InterActionEvent event) {
        io.github.kloping.qqbot.entities.qqpd.InterAction interaction = null;
        try { interaction = event.getInterAction(); } catch (Throwable ignored) { }
        String data = null;
        try {
            if (interaction != null && interaction.getData() != null
                && interaction.getData().getResolved() != null) {
                data = interaction.getData().getResolved().getButton_data();
            }
        } catch (Throwable ignored) { }
        final String buttonData = data == null ? "" : data;

        // 官方要求：收到互动事件后必须回应，否则客户端会一直 loading 直到超时。
        // 真正处理成功才回 0；无权限、被他人点击、已过期等一律回非零让客户端静默。
        // respondOnce 保证只回应一次，末尾兜底回应避免漏回导致一直 loading。
        final boolean[] responded = { false };
        final InterActionEvent finalEvent = event;
        Function1<Integer, Unit> respondOnce = code -> {
            if (!responded[0]) {
                responded[0] = true;
                respondQuietly(finalEvent, code);
            }
            return Unit.INSTANCE;
        };

        try {
            String groupOpenId = "";
            String memberOpenId = "";
            try {
                if (interaction != null) {
                    if (interaction.getGroupOpenid() != null) groupOpenId = interaction.getGroupOpenid();
                    if (interaction.getGroupMemberOpenid() != null) memberOpenId = interaction.getGroupMemberOpenid();
                }
            } catch (Throwable ignored) { }
            boolean handled = UnbindConfirmation.INSTANCE.onInteraction(
                groupOpenId, memberOpenId, buttonData, respondOnce) != null;
            if (!handled) {
                AgentManager.onInteraction(BotShared.getPlugin(), buttonData,
                    groupOpenId, memberOpenId, respondOnce);
            }
        } catch (Throwable error) {
            try {
                BotShared.getPlugin().log_error("处理互动事件失败: " + error.getMessage());
            } catch (Throwable ignored) { }
        } finally {
            // 流程里没有明确回应过（例如数据格式异常提前返回）时静默收尾
            respondOnce.invoke(InteractionOutcome.SILENT.code);
        }
    }

    /** 回应互动事件。失败只记 debug 日志——这个端点偶发 405，但不影响按钮功能。 */
    private void respondQuietly(InterActionEvent event, int code) {
        try {
            event.response(code);
        } catch (Throwable error) {
            try {
                BotShared.getPlugin().log_debug("回应互动事件失败: " + error.getMessage());
            } catch (Throwable ignored) { }
        }
    }
}
