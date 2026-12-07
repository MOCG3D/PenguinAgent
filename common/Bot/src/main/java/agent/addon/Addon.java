package agent.addon;

/** 已注册的 HuHoBot 扩展元数据（原 KT data class）。 */
public final class Addon {
    public final String name;
    public final String version;
    public final String description;
    public final String author;

    public Addon(String name, String version, String description, String author) {
        this.name = name;
        this.version = version == null ? "1.0.0" : version;
        this.description = description == null ? "" : description;
        this.author = author == null ? "" : author;
    }

    public Addon(String name) { this(name, "1.0.0", "", ""); }

    public Addon(String name, String version) { this(name, version, "", ""); }

    public String getName() { return name; }
    public String getVersion() { return version; }
    public String getDescription() { return description; }
    public String getAuthor() { return author; }
}
