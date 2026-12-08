package agent.ai;

import java.util.List;
import java.util.Map;

/**
 * Agent Pro 扩展桥：把平台脚本扩展系统（JS/Lua 热加载引擎）暴露给 AI Agent。
 *
 * 平台实现本接口并在 HuHoBot.getExtensionBridge() 返回实例；
 * 未实现（返回 null）时 Agent Pro 相关工具对 AI 不可见。
 *
 * 崩溃应对契约（实现方必须遵守）：
 * - write 扩展前先备份旧版；reload 失败时自动回滚到旧版并重新加载；
 * - 加载失败的扩展不得影响其他扩展与本插件主进程；
 * - 所有操作异步执行，返回值已包含成功/失败与错误信息。
 */
public interface ExtensionBridge {

    /** 列出全部扩展：name → 状态摘要（loaded / unloaded / error）。 */
    Map<String, String> listExtensions();

    /** 读取扩展入口源码；不存在返回 null。 */
    String readExtension(String name);

    /**
     * 写入（创建或覆盖）扩展入口源码。
     *
     * @param name     扩展名（目录名，自动清洗非法字符）
     * @param language js 或 lua
     * @param code     入口源码全文
     * @return 写入结果描述（含备份/回滚信息）
     */
    String writeExtension(String name, String language, String code);

    /**
     * 热加载 / 热重载一个扩展；失败时自动回滚到上一版本并重新加载。
     *
     * @return 加载结果（成功 / 失败原因 / 已回滚说明）
     */
    String reloadExtension(String name);

    /** 热卸载一个扩展（注册的命令/事件回调全部注销）。 */
    String unloadExtension(String name);

    /** 删除一个扩展（先卸载再删目录）。 */
    String deleteExtension(String name);

    /** 当前 Agent Pro 运行状态摘要（已加载数 / 目录路径）。 */
    List<String> statusLines();

    /** 扩展系统使用的 API 版本说明（给 AI 的提示词）。 */
    String apiSummary();
}
