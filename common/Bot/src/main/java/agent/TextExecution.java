package agent;

import agent.provider.HExecution;
import java.util.concurrent.CompletableFuture;

/** 直接返回固定文本的命令执行结果（原 KT private class）。 */
final class TextExecution implements HExecution {
    private final String text;
    private final HuHoBot bot;

    TextExecution(String text, HuHoBot bot) {
        this.text = text;
        this.bot = bot;
    }

    @Override
    public String getRawString() { return text; }

    @Override
    public CompletableFuture<HExecution> execute(String command) {
        return bot.sendCommand(command);
    }
}
