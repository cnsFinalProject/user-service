package com.br.user.dto;

import java.time.Instant;

/**
 * INT-USR-06 관리자 회원 상세(userId) 항목 DTO (API-ADM-11 member 규격).
 * signupStep과 pendingExpiresAt은 유효한 PENDING 상태일 때만 채워지며 그 외 상태는 null이다.
 */
public record AdminUserDetailItem(
    Long userId,
    String loginIdMasked,
    String nameMasked,
    String phoneMasked,
    String status,
    boolean identityVerified,
    boolean primaryAccountSet,
    boolean pinLocked,
    String signupStep,
    Instant pendingExpiresAt,
    Instant createdAt
) {
    @Override
    public String toString() {
        return "AdminUserDetailItem[userId=" + userId
            + ", status=" + status
            + ", identityVerified=" + identityVerified
            + ", primaryAccountSet=" + primaryAccountSet
            + ", pinLocked=" + pinLocked
            + ", signupStep=" + signupStep
            + ", createdAt=" + createdAt + "]";
    }
}
