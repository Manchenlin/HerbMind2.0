package com.herbmind.common.api;

/**
 * 错误码全集（docs/05 §10.2）。数值是契约的一部分，不得改名改值。
 * <p>模型服务不可用不在此列：它按 NFR-21 降级为 {@code status=degraded} 的成功响应。
 */
public enum ErrorCode {

    PARAM_INVALID(1001, "参数缺失或格式不合法"),
    PAGE_OUT_OF_RANGE(1002, "分页参数越界"),
    UNAUTHORIZED(2001, "未登录或令牌失效"),
    FORBIDDEN(2002, "角色无权访问"),
    NOT_FOUND(3001, "目标不存在或已删除"),
    NO_QUALIFIED_RECORD(3002, "所选范围内无合格记录"),
    CONTENT_REJECTED(3003, "内容安全检测未通过"),
    DUPLICATE_REQUEST(3004, "重复提交"),
    ILLEGAL_STATE(3005, "当前状态不允许该操作"),
    INTERNAL_ERROR(5001, "系统内部错误"),
    DEPENDENCY_UNAVAILABLE(5002, "依赖服务不可用");

    private final int code;
    private final String defaultMsg;

    ErrorCode(int code, String defaultMsg) {
        this.code = code;
        this.defaultMsg = defaultMsg;
    }

    public int code() {
        return code;
    }

    public String defaultMsg() {
        return defaultMsg;
    }
}
