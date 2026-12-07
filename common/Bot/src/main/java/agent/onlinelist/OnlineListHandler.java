package agent.onlinelist;

/** 平台注册的在线列表图片渲染器。 */
public interface OnlineListHandler {
    boolean handle(String groupOpenId, int requestedPage, OnlineListImageReply reply);
}
