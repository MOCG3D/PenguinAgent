package agent.spigot.commands;

import agent.spigot.HuHoBotSpigot;
import agent.web.WebPanelClient;
import agent.web.WebUiPassword;
import agent.web.WebUiServer;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;

public class HuHoBotCommand implements TabExecutor {
    private static final List<String> SUBCOMMANDS = Arrays.asList(
        "reload", "info", "password", "webui", "webpanel", "config", "modules", "scripts", "help");

    private final HuHoBotSpigot plugin;

    public HuHoBotCommand(HuHoBotSpigot plugin) { this.plugin = plugin; }

    /** 原 KT internal fun permissionFor → public static（跨文件调用）。 */
    public static String permissionFor(String action) {
        if ("qqbind".equals(action)) return "huhobot.qqbind";
        if ("send".equals(action)) return "huhobot.send";
        return "huhobot.command";
    }

    private static String usageFor(String action) {
        switch (action) {
            case "qqbind": return "<验证码>";
            case "at": return "<群成员昵称> <消息内容>";
            default: return "<消息内容>";
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String action = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : null;
        if (!sender.hasPermission(permissionFor(action))) {
            sender.sendMessage(ChatColor.RED + "你没有执行此命令的权限。");
            return true;
        }
        if (GameCommandRoutes.MOVABLE.contains(action)
            && !plugin.getHandoverSubcommands().contains(action)) {
            sender.sendMessage("用法：" + plugin.getGameCommandPath(action) + " " + usageFor(action));
            return true;
        }
        if (action == null) {
            sendHelp(sender, label);
            return true;
        }
        switch (action) {
            case "reload": {
                plugin.fullRestart();
                sender.sendMessage(ChatColor.GOLD + "已提交后台重载；资源准备完成后会在控制台提示。");
                break;
            }
            case "info": {
                sender.sendMessage("平台: " + plugin.getPlatform() + "\n版本: " + plugin.getPluginVersion());
                break;
            }
            case "password": {
                handlePassword(sender, args);
                break;
            }
            case "manage": {
                agent.remote.RemoteManagement.sendTemporaryLink(plugin,
                    args.length > 1 ? args[1] : "primary", sender::sendMessage);
                break;
            }
            case "webpanel": {
                handleWebPanel(sender);
                break;
            }
            case "config": {
                handleConfig(sender, args);
                break;
            }
            case "scripts": {
                handleScripts(sender, args);
                break;
            }
            case "modules": {
                handleModules(sender, args);
                break;
            }
            case "webui": {
                int port = plugin.getWebUiPort();
                sender.sendMessage("WebUI 地址: http://localhost:" + port + "\n"
                    + "WebUI 密码: " + currentPasswordHint());
                break;
            }
            // 指令冲突回退：原命令被其他插件占用时，改用 /huhobot <子命令>
            case "qqbind": {
                new QqBindCommand().onCommand(sender, command, label + " qqbind", dropFirst(args));
                break;
            }
            case "at": {
                new AtCommand().onCommand(sender, command, label + " at", dropFirst(args));
                break;
            }
            case "send": {
                new SendCommand(plugin).onCommand(sender, command, label + " send", dropFirst(args));
                break;
            }
            default: {
                sendHelp(sender, label);
                break;
            }
        }
        return true;
    }

    private static String[] dropFirst(String[] args) {
        return Arrays.copyOfRange(args, 1, args.length);
    }

    private void handlePassword(CommandSender sender, String[] args) {
        String newPassword = args.length > 1 ? args[1] : null;
        if (newPassword == null) {
            sender.sendMessage("用法: " + plugin.getGameCommandPath("huhobot") + " password <新密码>");
            return;
        }
        if (WebUiPassword.changePassword(newPassword)) {
            WebUiServer.invalidateAllTokens();
            sender.sendMessage(ChatColor.GREEN + "WebUI 密码已修改。");
        } else {
            sender.sendMessage(ChatColor.RED + "密码修改失败（密码需至少 6 位）。");
        }
    }

    /**
     * `/hb webpanel`：把当前 config.yml 上传到 Cloudflare Worker，返回可在线编辑的面板链接。
     * 网络请求放到异步线程，避免卡住主线程。
     */
    private void handleWebPanel(CommandSender sender) {
        sender.sendMessage(ChatColor.GOLD + "正在上传 config.yml 并生成 WebPanel 链接…");
        plugin.submitAsync(() -> {
            String message;
            try {
                File file = plugin.getConfigFile();
                if (!file.isFile()) {
                    throw new IllegalStateException("找不到 config.yml，请先启动一次插件生成默认配置");
                }
                String content = new String(java.nio.file.Files.readAllBytes(file.toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
                WebPanelClient.UploadResult result = WebPanelClient.upload(file, content, file.getName());
                message = ChatColor.GREEN + "WebPanel 链接: " + ChatColor.AQUA + result.getUrl() + "\n"
                    + ChatColor.GRAY + "在网页上修改并保存后，执行 " + ChatColor.AQUA + result.getCommand()
                    + ChatColor.GRAY + " 即可应用到服务器。";
            } catch (Exception error) {
                message = ChatColor.RED + "生成 WebPanel 失败：" + error.getMessage();
            }
            String finalMessage = message;
            if (plugin.isEnabled()) {
                try { plugin.submit(() -> sender.sendMessage(finalMessage)); } catch (Exception ignored) { }
            }
        });
    }

    /** `/hb config <面板ID>`：拉取 WebPanel 保存后的完整配置，写盘并重载。 */
    private void handleConfig(CommandSender sender, String[] args) {
        String token = args.length > 1 && args[1] != null ? args[1].trim() : "";
        if (!token.matches("[a-z0-9]{10}")) {
            sender.sendMessage("用法: " + plugin.getGameCommandPath("huhobot") + " config <面板ID>");
            return;
        }
        sender.sendMessage(ChatColor.GOLD + "正在从 WebPanel 拉取配置并重载，请稍候…");
        plugin.submitAsync(() -> {
            String message;
            try {
                String text = WebPanelClient.fetchConfig(plugin.getConfigFile(), token);
                if (plugin.applyWebPanelConfig(text)) {
                    message = ChatColor.GREEN + "已应用 WebPanel 配置，服务器正在后台重载。";
                } else {
                    message = ChatColor.RED + "配置未应用，请查看控制台日志（原 config.yml 已保留）。";
                }
            } catch (Exception error) {
                message = ChatColor.RED + "应用 WebPanel 配置失败：" + error.getMessage();
            }
            String finalMessage = message;
            if (plugin.isEnabled()) {
                try { plugin.submit(() -> sender.sendMessage(finalMessage)); } catch (Exception ignored) { }
            }
        });
    }

    /**
     * `/huhobot modules install <模块名> <HTTPS地址> <SHA256>`
     * 大模块流式下载（字体等资源），不在主线程解压。
     */
    private void handleModules(CommandSender sender, String[] args) {
        if (args.length < 5 || !"install".equals(args[1])) {
            sender.sendMessage("用法: " + plugin.getGameCommandPath("huhobot")
                + " modules install <font-名字> <HTTPS地址[,镜像]> <SHA256>");
            return;
        }
        sender.sendMessage("大模块正在后台流式下载；不会在主线程解压或启用，完成后需重启");
        plugin.submitAsync(() -> {
            String message;
            try {
                message = agent.spigot.scripting.ModuleDownloads.stage(
                    plugin.getDataDirectory() != null ? plugin.getDataDirectory()
                        : new File(plugin.getDataFolder(), "data"),
                    args[2], plugin.getPluginVersion(),
                    Arrays.asList(args[3].split(",")), args[4]);
            } catch (Throwable error) {
                message = "模块下载未启用: " + error.getMessage();
            }
            String finalMessage = message;
            if (plugin.isEnabled()) {
                try { plugin.submit(() -> sender.sendMessage(finalMessage)); } catch (Exception ignored) { }
            }
        });
    }

    private void handleScripts(CommandSender sender, String[] args) {
        String action = args.length > 1 && args[1] != null ? args[1].toLowerCase(Locale.ROOT) : null;
        if ("install".equals(action)) {
            if (args.length < 5) {
                sender.sendMessage("用法: " + plugin.getGameCommandPath("huhobot")
                    + " scripts install <目录名> <HTTPS地址[,镜像地址]> <SHA256>");
                return;
            }
            String name = args[2];
            List<String> urls = new ArrayList<>();
            for (String url : args[3].split(",")) {
                if (url != null && !url.trim().isEmpty()) urls.add(url);
            }
            String sha = args[4];
            sender.sendMessage("开始校验并下载扩展；下载完成不会自动执行");
            plugin.submitAsync(() -> {
                String message;
                try {
                    agent.spigot.scripting.AddonSources.installZip(
                        new File(plugin.getDataFolder(), "addons"), name, urls, sha);
                    message = "扩展已下载并校验；确认可信后执行 "
                        + plugin.getGameCommandPath("huhobot") + " scripts reload " + name;
                } catch (Throwable error) {
                    message = "扩展安装未完成: " + error.getMessage();
                }
                String finalMessage = message;
                try { plugin.submit(() -> sender.sendMessage(finalMessage)); } catch (Exception ignored) { }
            });
            return;
        }
        if (!"reload".equals(action)) {
            sender.sendMessage("用法: " + plugin.getGameCommandPath("huhobot") + " scripts reload [插件名]");
            return;
        }
        agent.spigot.scripting.ScriptAddonLoader loader = plugin.getScriptAddonLoader();
        if (loader == null) {
            sender.sendMessage(ChatColor.RED + "脚本加载器未初始化");
            return;
        }
        long start = System.currentTimeMillis();
        String target = args.length > 2 ? args[2] : null;
        sender.sendMessage("扩展正在后台准备；主线程仍可处理其它命令");
        java.util.concurrent.CompletableFuture<List<agent.spigot.scripting.ScriptLoadResult>> future =
            target == null ? loader.reloadAllAsync() : loader.reloadOneAsync(target)
                .thenApply(java.util.Collections::singletonList);
        future.whenComplete((results, error) -> {
            if (!plugin.isEnabled()) return;
            try {
                plugin.submit(() -> {
                    if (error != null) {
                        sender.sendMessage("扩展重载失败: " + error.getMessage());
                    } else {
                        long success = results.stream().filter(r -> r.success()).count();
                        long failed = results.stream().filter(r -> !r.success() && !r.skipped()).count();
                        sender.sendMessage("扩展重载完成：" + success + " 成功，" + failed
                            + " 失败，" + (System.currentTimeMillis() - start) + "ms");
                        for (agent.spigot.scripting.ScriptLoadResult result : results) {
                            if (!result.success()) sender.sendMessage(result.formatted());
                        }
                    }
                });
            } catch (Exception ignored) { }
        });
    }

    /** 密码文件不存在时返回"启动时自动生成"，否则提示查看配置文件。 */
    private String currentPasswordHint() {
        return WebUiPassword.isConfigured()
            ? "已设置（可用 " + plugin.getGameCommandPath("huhobot") + " password 修改）"
            : "首次启动时自动生成";
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String prefix = args.length > 0 && args[0] != null ? args[0].toLowerCase(Locale.ROOT) : "";
        List<String> available = new ArrayList<>();
        for (String key : SUBCOMMANDS) {
            if (!available.contains(key)) available.add(key);
        }
        for (String key : plugin.getHandoverSubcommands()) {
            if (!available.contains(key)) available.add(key);
        }
        available.removeIf(key -> !sender.hasPermission(permissionFor(key)));
        if (args.length <= 1) {
            List<String> out = new ArrayList<>();
            for (String key : available) {
                if (key.startsWith(prefix)) out.add(key);
            }
            return out;
        }
        if (!available.contains(prefix)) return java.util.Collections.emptyList();
        if ("at".equals(prefix)) {
            List<String> result = new AtCommand().onTabComplete(sender, command, alias, dropFirst(args));
            return result != null ? result : java.util.Collections.emptyList();
        }
        if (args.length == 2 && "scripts".equals(prefix)) {
            List<String> out = new ArrayList<>();
            for (String key : Arrays.asList("reload", "install")) {
                if (key.startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(key);
            }
            return out;
        }
        if (args.length == 3 && "scripts".equals(prefix) && "reload".equalsIgnoreCase(args[1])) {
            String partial = args[2] != null ? args[2].toLowerCase(Locale.ROOT) : "";
            agent.spigot.scripting.ScriptAddonLoader loader = plugin.getScriptAddonLoader();
            if (loader == null || loader.listScriptFileNames() == null) {
                return java.util.Collections.emptyList();
            }
            List<String> out = new ArrayList<>();
            for (String name : loader.listScriptFileNames()) {
                if (name.toLowerCase(Locale.ROOT).startsWith(partial)) out.add(name);
            }
            return out;
        }
        return java.util.Collections.emptyList();
    }

    private void sendHelp(CommandSender sender, String label) {
        if (sender.hasPermission("huhobot.command")) {
            sender.sendMessage("/" + label + " reload - 重载配置和有修改的功能");
            sender.sendMessage("/" + label + " info - 查看版本信息");
            sender.sendMessage("/" + label + " password <新密码> - 修改 WebUI 登录密码");
            sender.sendMessage("/" + label + " webui - 查看本机 WebUI 地址");
            sender.sendMessage("/" + label + " webpanel - 上传配置并生成在线 WebPanel 链接");
            sender.sendMessage("/" + label + " config <面板ID> - 应用 WebPanel 上保存的配置");
            sender.sendMessage("/" + label + " scripts reload [扩展名] - 后台重载扩展");
            sender.sendMessage("/" + label + " modules install <模块名> <HTTPS地址> <SHA256> - 后台下载字体资源");
        }
        for (String key : plugin.getHandoverSubcommands()) {
            if (sender.hasPermission(permissionFor(key))) {
                sender.sendMessage("/" + label + " " + key + " " + usageFor(key) + "（原指令被占用）");
            }
        }
    }
}
