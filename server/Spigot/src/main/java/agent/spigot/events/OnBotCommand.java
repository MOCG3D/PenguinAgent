package agent.spigot.events;

import agent.adapter.api.MsgPack;
import io.github.kloping.qqbot.entities.ex.Keyboard;
import java.util.function.Function;
import java.util.function.BiFunction;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** 命中 HuHoBot 自定义命令时触发的 Bukkit 事件（原 KT class；回调改为 Java 函数接口）。 */
public class OnBotCommand extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();

    public final MsgPack msgPack;
    private final Function<String, Boolean> replyTextAction;
    private final BiFunction<String, Keyboard, Boolean> replyMarkdownAction;
    private boolean cancelled = false;

    public OnBotCommand(MsgPack msgPack,
                        Function<String, Boolean> replyTextAction,
                        BiFunction<String, Keyboard, Boolean> replyMarkdownAction) {
        this.msgPack = msgPack;
        this.replyTextAction = replyTextAction;
        this.replyMarkdownAction = replyMarkdownAction;
    }

    public MsgPack getMsgPack() { return msgPack; }

    public MsgPack getMessage() { return msgPack; }

    @Override
    public boolean isCancelled() { return cancelled; }

    @Override
    public void setCancelled(boolean cancel) { cancelled = cancel; }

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
