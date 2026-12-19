package com.br.user.service;

import com.br.common.error.ErrorCode;
import org.springframework.http.HttpStatus;

/**
 * user-service 전용 오류 코드 (API 명세서 오류 코드 탭 기준).
 * 공통 오류 코드(VALIDATION_FAILED, UNAUTHENTICATED 등)는 common의 CommonErrorCode를 그대로 사용한다.
 */
public enum UserErrorCode implements ErrorCode {

    LOGIN_ID_TAKEN(HttpStatus.CONFLICT, "이미 사용 중인 아이디예요."),
    PASSWORD_POLICY(HttpStatus.UNPROCESSABLE_CONTENT, "비밀번호는 8자 이상이며 영문 소문자, 숫자, 특수문자를 모두 포함해야 해요."),
    PASSWORD_CONFIRM_MISMATCH(HttpStatus.UNPROCESSABLE_CONTENT, "비밀번호와 비밀번호 확인이 일치하지 않아요."),
    IDENTITY_NOT_VERIFIED(HttpStatus.UNPROCESSABLE_CONTENT, "본인인증이 완료되지 않았어요. 다시 시도해 주세요.");

    private final HttpStatus status;
    private final String message;

    UserErrorCode(HttpStatus status, String message) {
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
