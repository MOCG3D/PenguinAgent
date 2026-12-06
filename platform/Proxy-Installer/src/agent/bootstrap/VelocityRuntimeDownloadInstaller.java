package agent.bootstrap;

import com.velocitypowered.api.plugin.Plugin;

/** Velocity 端入口：首启下载完整 Proxy 插件。 */
@Plugin(id = "huhobotpenguinrd", name = "HuHoBotPenguinRD", version = "2.2.0",
    description = "HuHoBot Penguin 运行时下载版安装器", authors = {"MOCG3D"})
public final class VelocityRuntimeDownloadInstaller {
    public VelocityRuntimeDownloadInstaller() {
        if (ProxyInstall.fullPresent()) {
            System.out.println("[HuHoBotPenguinRD] 完整版已就绪，重启代理端后生效");
            return;
        }
        ProxyInstall.install(null);
    }
}
