package com.br.user.dto;

import java.time.LocalDate;

/**
 * API-USR-19 내 정보 조회(GET /api/v1/me) 응답 DTO (공통 데이터 정의 Me 기준).
 */
public record MeResponse(
    Long userId,
    String loginId,
    String status,
    String nextStep,
    String name,
    String phoneMasked,
    LocalDate birthDate,
    AccountView primaryAccount,
    boolean pinSet,
    boolean pinLocked,
    int pinFailedCount,
    boolean kakaoLinked
) {
    @Override
    public String toString() {
        return "MeResponse[userId=" + userId
            + ", status=" + status
            + ", nextStep=" + nextStep
            + ", pinSet=" + pinSet
            + ", pinLocked=" + pinLocked
            + ", pinFailedCount=" + pinFailedCount
            + ", kakaoLinked=" + kakaoLinked
            + ", hasPrimaryAccount=" + (primaryAccount != null) + "]";
    }
}
