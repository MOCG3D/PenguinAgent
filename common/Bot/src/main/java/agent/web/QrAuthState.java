package agent.web;

/** 扫码授权状态快照（原 KT data class）。 */
public final class QrAuthState {
    public final boolean supported;
    public final String state;
    public final String qrUrl;
    public final String qrImageBase64;
    public final String message;
    public final int refreshCount;
    public final String appId;

    public static final QrAuthState UNSUPPORTED = new QrAuthState(
        false, "unsupported", "", "",
        "当前平台不支持扫码授权，请手动配置 bot.app-id 与 bot.secret", 0, "");

    public QrAuthState(boolean supported, String state, String qrUrl, String qrImageBase64,
                       String message, int refreshCount, String appId) {
        this.supported = supported;
        this.state = state;
        this.qrUrl = qrUrl == null ? "" : qrUrl;
        this.qrImageBase64 = qrImageBase64 == null ? "" : qrImageBase64;
        this.message = message == null ? "" : message;
        this.refreshCount = refreshCount;
        this.appId = appId == null ? "" : appId;
    }

    public boolean isSupported() { return supported; }
    public String getState() { return state; }
    public String getQrUrl() { return qrUrl; }
    public String getQrImageBase64() { return qrImageBase64; }
    public String getMessage() { return message; }
    public int getRefreshCount() { return refreshCount; }
    public String getAppId() { return appId; }
}
