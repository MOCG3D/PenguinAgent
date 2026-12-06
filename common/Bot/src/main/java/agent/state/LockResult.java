package agent.state;

/** 锁定/解锁操作的结果。 */
public enum LockResult {
    /** 状态已改变 */
    UPDATED,
    /** 该角色不属于这个 QQ 号 */
    NOT_FOUND,
    /** 已经处于目标状态 */
    UNCHANGED
}

