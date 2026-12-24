package com.br.user.dto;

import java.time.Instant;

/**
 * API-USR-17 아이디 찾기 응답 DTO.
 *
 * @param maskedLoginId      마스킹한 로그인 아이디 (예: ba******)
 * @param createdAt          가입일 (UTC Instant)
 * @param passwordResetToken 비밀번호 재설정(API-USR-18)으로 바로 이어갈 수 있는 5분 1회용 확인 토큰
 */
public record FindLoginIdResponse(
    String maskedLoginId,
    Instant createdAt,
    String passwordResetToken
) {
    @Override
    public String toString() {
        return "FindLoginIdResponse[maskedLoginId=" + maskedLoginId
            + ", createdAt=" + createdAt
            + ", passwordResetToken=***]";
    }
}
