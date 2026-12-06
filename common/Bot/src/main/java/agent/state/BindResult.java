package agent.state;

/** 绑定操作的结果。 */
public enum BindResult {
    /** 绑定成功 */
    SUCCESS,
    /** 该 QQ 号已经绑定过这个角色 */
    ALREADY_BOUND,
    /** 已达到 `binding.max-bindings` 上限 */
    LIMIT_REACHED,
    /** 该角色已被其他 QQ 号绑定 */
    PLAYER_TAKEN,
    /** 角色名为空或含有会破坏存档格式的字符 */
    INVALID_NAME
}

