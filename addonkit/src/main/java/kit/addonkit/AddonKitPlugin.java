package kit.addonkit;

import kit.addonkit.detect.CapabilityReport;
import kit.addonkit.lang.LangModule;
import kit.addonkit.port.FeaturePortModule;
import kit.addonkit.remote.RemoteClientModule;
import kit.addonkit.script.ScriptBridgeModule;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;

/**
 * HuHoBot-AddonKit 主类。
 *
 * 设计原则（与宿主 HuHoBot 的 Addon 哲学一致）：
 * - 每个模块默认关闭、自由开关；
 * - 启动时先做能力探测：宿主已原生提供的能力绝不重复接管（报告里明确"由宿主提供"）；
 * - 所有对外交互走 /addonkit 命令，输出全部中文。
 */
public final class AddonKitPlugin extends JavaPlugin {

    private ScriptBridgeModule scriptBridge;
    private RemoteClientModule remoteClient;
    private LangModule langModule;
    private FeaturePortModule featurePort;
    private CapabilityReport report;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        report = new CapabilityReport(this);
        report.probe();

        boolean any = false;
        if (getConfig().getBoolean("script-bridge.enabled", false)) {
            scriptBridge = new ScriptBridgeModule(this, report);
            scriptBridge.start();
            any = true;
        }
        if (getConfig().getBoolean("remote-client.enabled", false)) {
            remoteClient = new RemoteClientModule(this, report);
            remoteClient.start();
            any = true;
        }
        if (getConfig().getBoolean("native-lang.enabled", false)) {
            langModule = new LangModule(this, report);
            langModule.start();
            any = true;
        }
        if (getConfig().getBoolean("feature-port.enabled", false)) {
            featurePort = new FeaturePortModule(this, report);
            featurePort.start();
            any = true;
        }

        getLogger().info("AddonKit 已启用"
                + (any ? "（至少一个模块开启；/addonkit report 查看能力探测报告）"
                       : "（全部模块处于关闭状态；编辑 config.yml 后 /addonkit reload）"));
    }

    @Override
    public void onDisable() {
        stopQuietly(scriptBridge);
        stopQuietly(remoteClient);
        stopQuietly(langModule);
        stopQuietly(featurePort);
        getLogger().info("AddonKit 已停用，所有模块已回收。");
    }

    private void stopQuietly(AutoCloseable m) {
        if (m == null) return;
        try {
            m.close();
        } catch (Exception e) {
            getLogger().warning("模块停止异常（已忽略）: " + e.getMessage());
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "report" : args[0].toLowerCase();
        switch (sub) {
            case "report" -> {
                for (String line : report.render()) sender.sendMessage(line);
            }
            case "reload" -> {
                reloadConfig();
                sender.sendMessage("§a配置已重读；涉及模块启停的变更需重启服务器生效。");
            }
            case "lang" -> {
                if (langModule == null) {
                    sender.sendMessage("§7原生语言模块未启用（config.yml: native-lang.enabled）。");
                } else {
                    for (String line : langModule.status()) sender.sendMessage(line);
                }
            }
            case "port" -> {
                if (featurePort == null) {
                    sender.sendMessage("§7功能移植模块未启用（config.yml: feature-port.enabled）。");
                } else {
                    for (String line : featurePort.status()) sender.sendMessage(line);
                }
            }
            default -> sender.sendMessage("§7用法: /addonkit [report|reload|lang|port]");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length <= 1) {
            for (String s : List.of("report", "reload", "lang", "port")) {
                if (args.length == 0 || s.startsWith(args[0].toLowerCase())) out.add(s);
            }
        }
        return out;
    }
}
