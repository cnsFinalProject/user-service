package com.br.common.error;

import java.util.Map;

/**
 * 업무 규칙으로 요청을 거절할 때 던진다. GlobalExceptionHandler가 명세의 Error 모양으로 바꾼다.
 *
 * <pre>
 * throw new BusinessException(CommonErrorCode.INVALID_STATE, Map.of("status", contract.getStatus()));
 * </pre>
 */
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;
    private final Map<String, Object> details;

    public BusinessException(ErrorCode errorCode) {
        this(errorCode, Map.of());
    }

    public BusinessException(ErrorCode errorCode, Map<String, Object> details) {
        this(errorCode, errorCode.message(), details);
    }

    /** 기본 문장 대신 다른 문장을 보여 줘야 할 때만 쓴다. */
    public BusinessException(ErrorCode errorCode, String message, Map<String, Object> details) {
        super(message);
        this.errorCode = errorCode;
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    public Map<String, Object> getDetails() {
        return details;
    }
}
