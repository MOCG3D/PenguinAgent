package agent.bootstrap;

import net.md_5.bungee.api.plugin.Plugin;

/** Bungee 端入口：首启下载完整 Proxy 插件。 */
public final class BungeeRuntimeDownloadInstaller extends Plugin {
    @Override
    public void onEnable() {
        if (ProxyInstall.fullPresent()) {
            getLogger().info("完整版已就绪，重启代理端后生效");
            return;
        }
        getLogger().info("开始下载完整版 Proxy 插件（多源 + SHA-256 校验）");
        ProxyInstall.install(null);
    }
}
