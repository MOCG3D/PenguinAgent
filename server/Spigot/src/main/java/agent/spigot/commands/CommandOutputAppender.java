package agent.spigot.commands;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.layout.PatternLayout;

/** 控制台输出捕获 Appender（原 KT class；getInstance/移除伴生 → Java static）。 */
public final class CommandOutputAppender extends AbstractAppender {
    private static volatile CommandOutputAppender instance;

    private final CopyOnWriteArrayList<String> messages = new CopyOnWriteArrayList<>();
    private volatile boolean capturing = false;

    private CommandOutputAppender() {
        super("CommandOutputAppender", null,
            PatternLayout.createDefaultLayout(), true, Property.EMPTY_ARRAY);
        start();
    }

    public static CommandOutputAppender getInstance() {
        CommandOutputAppender current = instance;
        if (current != null) return current;
        CommandOutputAppender appender = new CommandOutputAppender();
        Logger rootLogger = (Logger) LogManager.getRootLogger();
        rootLogger.addAppender(appender);
        instance = appender;
        return appender;
    }

    public static void removeInstance() {
        CommandOutputAppender appender = instance;
        if (appender != null) {
            Logger rootLogger = (Logger) LogManager.getRootLogger();
            rootLogger.removeAppender(appender);
            appender.stop();
        }
        instance = null;
    }

    @Override
    public void append(org.apache.logging.log4j.core.LogEvent event) {
        if (capturing) {
            messages.add(event.getMessage().getFormattedMessage());
        }
    }

    public void startCapture() {
        messages.clear();
        capturing = true;
    }

    public List<String> stopCapture() {
        capturing = false;
        return List.copyOf(messages);
    }

    /** 返回当前已捕获的日志内容（不会停止捕获，也不会清空）。 */
    public List<String> getCaptured() { return List.copyOf(messages); }
}
