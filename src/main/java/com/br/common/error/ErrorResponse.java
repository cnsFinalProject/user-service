package com.br.common.error;

import java.util.List;
import java.util.Map;

/**
 * API 명세 '공통 객체' 시트의 Error. 모든 실패 응답의 본문이다.
 * gateway가 직접 만드는 오류도 같은 모양을 쓴다.
 */
public record ErrorResponse(
        String code,
        String message,
        List<FieldError> fieldErrors,
        Map<String, Object> details,
        String traceId
) {

    public record FieldError(String field, String reason) {
    }

    public static ErrorResponse of(ErrorCode code, String message, List<FieldError> fieldErrors,
                                   Map<String, Object> details, String traceId) {
        return new ErrorResponse(code.name(), message, fieldErrors, details, traceId);
    }
}
