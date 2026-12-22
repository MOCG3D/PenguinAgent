package kit.addonkit.port;

import kit.addonkit.AddonKitPlugin;
import kit.addonkit.detect.CapabilityReport;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * 模块 4：版本功能移植 —— 在没有相应能力的版本上提供新版本的功能。
 *
 * 首个移植项：现代化查在线。
 * - 探测宿主是否有 agent.spigot.OnlineListPlayer（v1.21+ 的本地图片渲染查在线）；
 * - 有 → 不接管（"由宿主提供"）；
 * - 没有 → 注册 /查在线：分页 + 延迟 ping + 游戏模式的现代化文本表格
 *   （雾蓝主题色，与新版查在线图片的视觉语义一致）；
 * - 图片级渲染（皮肤头像）预留 renderApi 钩子：若宿主 classpath 存在渲染管线类可后续接入。
 *
 * 后续移植项在此注册表模式上扩展：每项 = 探测目标类 + 接管逻辑 + 开关键。
 */
public final class FeaturePortModule implements AutoCloseable {

    private final AddonKitPlugin plugin;
    private final CapabilityReport report;
    private final List<Command> registered = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();

    public FeaturePortModule(AddonKitPlugin plugin, CapabilityReport report) {
        this.plugin = plugin;
        this.report = report;
    }

    public void start() {
        portOnlineList();
        plugin.getLogger().info("feature-port: " + String.join("；", notes));
    }

    private void portOnlineList() {
        if (!plugin.getConfig().getBoolean("feature-port.online-list.enabled", true)) {
            notes.add("现代化查在线：配置已关闭。");
            return;
        }
        if (report.has("online-modern")) {
            notes.add("现代化查在线：宿主已原生提供（OnlineListPlayer 存在），不接管。");
            return;
        }
        Command cmd = new Command("查在线", "现代化在线列表（AddonKit 移植版）", "/查在线 [页码]", List.of()) {
            @Override
            public boolean execute(CommandSender sender, String label, String[] args) {
                int page = 1;
                if (args.length > 0) {
                    try {
                        page = Math.max(1, Integer.parseInt(args[0]));
                    } catch (NumberFormatException ignored) {
                    }
                }
                renderOnlineList(sender, page);
                return true;
            }
        };
        try {
            Field f = Bukkit.getServer().getClass().getDeclaredField("commandMap");
            f.setAccessible(true);
            CommandMap map = (CommandMap) f.get(Bukkit.getServer());
            map.register("addonkit", cmd);
            registered.add(cmd);
            notes.add("现代化查在线：已接管 /查在线（宿主缺失该能力）。");
        } catch (Throwable t) {
            notes.add("现代化查在线：命令注册失败——" + t.getMessage());
        }
    }

    /** 现代化文本版在线列表：分页 + ping + 模式 + 头像钩子说明。 */
    private void renderOnlineList(CommandSender sender, int page) {
        String header = plugin.getConfig().getString("feature-port.online-list.header",
                "§b── 服务器在线列表 ──");
        String lineFmt = plugin.getConfig().getString("feature-port.online-list.line",
                "§7{name} §8| §f延迟 {ping}ms §8| §7{gamemode}");
        List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
        players.sort((a, b) -> Integer.compare(a.getPing(), b.getPing()));
        int perPage = 8;
        int pages = Math.max(1, (players.size() + perPage - 1) / perPage);
        page = Math.min(page, pages);
        sender.sendMessage(header + " §7(" + page + "/" + pages + "，共 " + players.size() + " 人)");
        if (players.isEmpty()) {
            sender.sendMessage("§7当前没有玩家在线。");
            return;
        }
        int start = (page - 1) * perPage;
        for (int i = start; i < Math.min(start + perPage, players.size()); i++) {
            Player p = players.get(i);
            String line = lineFmt
                    .replace("{name}", p.getName())
                    .replace("{ping}", String.valueOf(p.getPing()))
                    .replace("{gamemode}", p.getGameMode().name());
            sender.sendMessage(" §8· " + line);
        }
        if (page < pages) {
            sender.sendMessage("§8提示: /查在线 " + (page + 1) + " 查看下一页");
        }
        // 图片渲染钩子：宿主出现渲染管线（皮肤头像/玻璃主题）后，此分支可替换为图片输出
        if (report.has("online-modern")) {
            sender.sendMessage("§8(检测到宿主原生渲染，建议卸载本模块的查在线接管)");
        }
    }

    public List<String> status() {
        return new ArrayList<>(notes);
    }

    @Override
    public void close() {
        CommandMap map = null;
        try {
            Field f = Bukkit.getServer().getClass().getDeclaredField("commandMap");
            f.setAccessible(true);
            map = (CommandMap) f.get(Bukkit.getServer());
        } catch (Throwable ignored) {
        }
        for (Command c : registered) {
            if (map != null) c.unregister(map);
        }
        registered.clear();
    }
}
