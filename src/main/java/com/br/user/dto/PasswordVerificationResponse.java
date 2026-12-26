package com.br.user.dto;

/**
 * API-USR-24 비밀번호 확인 응답 DTO (5분, 1회용, 용도·회원 바인딩).
 */
public record PasswordVerificationResponse(
    String verificationToken
) {
    @Override
    public String toString() {
        return "PasswordVerificationResponse[verificationToken=****]";
    }
}
