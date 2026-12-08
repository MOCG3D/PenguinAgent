package agent.provider;

import java.util.concurrent.CompletableFuture;

/** 各平台原生命令执行接口（原 KT interface 语义 1:1）。 */
public interface CommandProvider {
    /** 各平台实现的原生命令执行方法，不处理 HuHoBot 自定义命令。 */
    CompletableFuture<HExecution> dispatchCommand(String command);
}
