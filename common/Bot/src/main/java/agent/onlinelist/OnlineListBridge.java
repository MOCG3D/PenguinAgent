package agent.onlinelist;

/**
 * 本地在线列表图片渲染的平台桥接（原 KT object 语义 1:1）。
 * 只有能在本地渲染的平台会注册 handler；未注册平台 handle 返回 false。
 */
public final class OnlineListBridge {
    public static volatile OnlineListHandler handler;

    private OnlineListBridge() { }

    public static OnlineListHandler getHandler() { return handler; }

    public static void setHandler(OnlineListHandler value) { handler = value; }

    /** 请求平台渲染一页在线列表图片并回复。 */
    public static boolean handle(String groupOpenId, int requestedPage, OnlineListImageReply reply) {
        OnlineListHandler active = handler;
        if (active == null) return false;
        try {
            return active.handle(groupOpenId, requestedPage, reply);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
