package agent.allay;

import agent.provider.HExecution;
import java.util.concurrent.CompletableFuture;
import org.allaymc.api.server.Server;

/** 控制台命令执行器：反射调用 Allay CommandRegistry（原 KT class）。 */
public final class AllayConsoleExecution implements HExecution {

    @Override
    public String getRawString() { return ""; }

    @Override
    public CompletableFuture<HExecution> execute(String command) {
        return CompletableFuture.supplyAsync(() -> {
            StringBuilder output = new StringBuilder();
            try {
                Object registry = findCommandRegistry();
                if (registry == null) throw new IllegalStateException("找不到 CommandRegistry");
                Object sender = Server.getInstance();
                java.lang.reflect.Method method = null;
                for (java.lang.reflect.Method m : registry.getClass().getMethods()) {
                    if (m.getName().equals("execute") && m.getParameterCount() == 2) {
                        method = m;
                        break;
                    }
                }
                if (method == null) throw new IllegalStateException("CommandRegistry.execute 未找到");
                String cleaned = command.startsWith("/") ? command.substring(1) : command;
                method.invoke(registry, sender, cleaned);
                output.append("已执行");
            } catch (Throwable t) {
                output.append("执行异常: ")
                    .append(t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
            }
            return new TextOut(output.toString());
        });
    }

    private Object findCommandRegistry() {
        try {
            Object server = Server.getInstance();
            for (java.lang.reflect.Method m : server.getClass().getMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType().getName().contains("CommandRegistry")) {
                    return m.invoke(server);
                }
            }
            return Class.forName("org.allaymc.api.command.CommandRegistry")
                .getMethod("getInstance").invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class TextOut implements HExecution {
        private final String text;

        TextOut(String text) { this.text = text; }

        @Override
        public String getRawString() { return text; }

        @Override
        public CompletableFuture<HExecution> execute(String command) {
            return CompletableFuture.completedFuture(this);
        }
    }
}
