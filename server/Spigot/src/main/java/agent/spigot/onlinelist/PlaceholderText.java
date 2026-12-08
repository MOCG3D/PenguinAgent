package agent.spigot.onlinelist;

/** Built-in variables for title/suffix templates; PlaceholderAPI runs afterwards（原 KT object）。 */
public final class PlaceholderText {
    private PlaceholderText() { }

    public static String expand(String input, String name, String display, String world,
                                int ping, String server, int online, int max) {
        return input
            .replace("{name}", name)
            .replace("{display}", display)
            .replace("{world}", world)
            .replace("{ping}", ping < 0 ? "—" : String.valueOf(ping))
            .replace("{server}", server)
            .replace("{online}", String.valueOf(online))
            .replace("{max}", String.valueOf(max));
    }
}
