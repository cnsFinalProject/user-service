package com.br.common.error;

import org.springframework.http.HttpStatus;

/**
 * 모든 서비스가 같이 쓰는 오류 코드. 이름과 HTTP 상태는 API 명세 '오류 코드' 시트를 따른다.
 */
public enum CommonErrorCode implements ErrorCode {

    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "입력한 값을 다시 확인해 주세요."),
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "로그인이 필요해요."),
    FORBIDDEN(HttpStatus.FORBIDDEN, "이 기능을 쓸 수 있는 권한이 없어요."),
    NOT_PARTY(HttpStatus.FORBIDDEN, "이 약속의 당사자만 볼 수 있어요."),
    NOT_FOUND(HttpStatus.NOT_FOUND, "찾는 주소가 없어요."),
    INVALID_STATE(HttpStatus.CONFLICT, "지금 상태에서는 할 수 없어요. 화면을 새로 불러와 주세요."),
    REQUEST_IN_PROGRESS(HttpStatus.CONFLICT, "같은 요청을 아직 처리하고 있어요."),
    IDEMPOTENCY_KEY_REUSED(HttpStatus.UNPROCESSABLE_CONTENT, "같은 요청 번호로 다른 내용이 들어왔어요."),
    RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "잠시 뒤에 다시 시도해 주세요."),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "일시적인 오류가 생겼어요. 잠시 뒤에 다시 시도해 주세요."),
    UPSTREAM_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "지금 연결이 원활하지 않아요. 잠시 뒤에 다시 시도해 주세요.");

    private final HttpStatus status;
    private final String message;

    CommonErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    @Override
    public HttpStatus status() {
        return status;
    }

    @Override
    public String message() {
        return message;
    }
}
