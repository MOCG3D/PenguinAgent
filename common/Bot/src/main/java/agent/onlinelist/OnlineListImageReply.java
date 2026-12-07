package agent.onlinelist;

/** 平台生成在线列表图片后的回调。实现方负责发送消息。 */
public interface OnlineListImageReply {
    /** 成功渲染 PNG 图片，png 为 PNG 数据。 */
    void image(byte[] png);

    /** 图片之后的补充文字。默认空实现。 */
    default void text(String message) { }

    /** 请求被冷却或并发限制拒绝。 */
    void busy();

    /** 页码超出范围。 */
    void outOfRange(int page, int totalPages);

    /** 渲染或发送失败。 */
    void failed(String message);
}
