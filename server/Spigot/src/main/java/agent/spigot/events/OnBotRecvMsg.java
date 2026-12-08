package agent.spigot.events;

import agent.adapter.api.MsgPack;
import io.github.kloping.qqbot.entities.ex.Keyboard;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** QQ Bot 收到群消息时触发的 Bukkit 事件（原 KT class；回调改 Java 函数接口）。 */
public class OnBotRecvMsg extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();

    public final MsgPack msgPack;
    private final Function<String, Boolean> replyTextAction;
    private final BiFunction<String, Keyboard, Boolean> replyMarkdownAction;
    private boolean cancelled = false;

    public OnBotRecvMsg(MsgPack msgPack,
                        Function<String, Boolean> replyTextAction,
                        BiFunction<String, Keyboard, Boolean> replyMarkdownAction) {
        this.msgPack = msgPack;
        this.replyTextAction = replyTextAction;
        this.replyMarkdownAction = replyMarkdownAction;
    }

    public OnBotRecvMsg(MsgPack msgPack) {
        this(msgPack, text -> false, (markdown, keyboard) -> false);
    }

    /** Java/Kotlin 插件使用的消息快照别名。 */
    public MsgPack getMsgPack() { return msgPack; }

    public MsgPack getMessage() { return msgPack; }

    @Override
    public boolean isCancelled() { return cancelled; }

    @Override
    public void setCancelled(boolean cancel) { cancelled = cancel; }

    /** 回复触发此事件的 QQ 群消息。 */
    public boolean reply(String text) { return replyTextAction.apply(text); }

    public boolean replyText(String text) { return reply(text); }

    public boolean replyMarkdown(String markdown) { return replyMarkdownAction.apply(markdown, null); }

    public boolean replyMarkdown(String markdown, Keyboard keyboard) {
        return replyMarkdownAction.apply(markdown, keyboard);
    }

    @Override
    public HandlerList getHandlers() { return HANDLERS; }

    public static HandlerList getHandlerList() { return HANDLERS; }
}
