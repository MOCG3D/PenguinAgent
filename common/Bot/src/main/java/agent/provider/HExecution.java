package agent.provider;

import java.util.concurrent.CompletableFuture;

/** 平台命令执行结果抽象（原 KT interface 语义 1:1）。 */
public interface HExecution {
    String getRawString();

    CompletableFuture<HExecution> execute(String command);
}
