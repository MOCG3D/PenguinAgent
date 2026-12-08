package agent.spigot.onlinelist;

/** Decides whether remote skin lookups are meaningful for this server configuration（原 KT object）。 */
public final class SkinPolicy {
    private SkinPolicy() { }

    public static boolean remoteLookupsEnabled(boolean configured, boolean serverOnlineMode, boolean offlineDefaultSkins) {
        return configured && !(offlineDefaultSkins && !serverOnlineMode);
    }
}
