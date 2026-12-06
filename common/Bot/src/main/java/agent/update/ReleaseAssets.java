package agent.update;

/**
 * 发布资产地址唯一来源：只接受版本号，下载地址由版本号推导，清单里的任何链接字段一律忽略。
 *
 * 背景：MEU.json 由仓库分支承载，PR 贡献者可以改写它。若允许清单携带下载地址，
 * 未经审核的提交就可能把强制 OTA 指向恶意文件。改为版本号推导后，地址永远指向
 * 官方仓库对应版本的 Release 资产；配合 SHA-256 与下载后 plugin.yml 版本复核，
 * 单独篡改清单版本号或哈希都无法让插件安装非官方构建。
 */
public final class ReleaseAssets {
    private static final String REPO = "HuHoBot/PenguinAgent";
    public static final String LATEST_MANIFEST =
        "https://raw.githubusercontent.com/" + REPO + "/master/MEU.json";

    private ReleaseAssets() { }

    /** 校验版本并返回官方 Release 资产地址；任何非规范版本号返回 null（拒绝而不是猜）。 */
    public static String spigotJarUrl(String version) {
        String clean = version.trim();
        if (clean.startsWith("v")) clean = clean.substring(1);
        // compare 返回非 null 即说明版本符合严格 semver 形态，不含路径分隔等危险字符。
        if (ReleasePolicy.compare(clean, "0.0.0") == null) return null;
        return "https://github.com/" + REPO + "/releases/download/v" + clean
            + "/HuHoBot-Penguin-" + clean + ".jar";
    }

    /** 与 spigotJarUrl 同源的代理清单地址（只用于读取，不用于下载 jar）。 */
    public static java.util.List<String> manifestCandidates() {
        return FetchRoutes.candidates(LATEST_MANIFEST);
    }
}
