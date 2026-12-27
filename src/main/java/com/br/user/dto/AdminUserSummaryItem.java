package com.br.user.dto;

import java.time.Instant;

/**
 * INT-USR-06 관리자 회원 검색(q) 항목 DTO (API-ADM-03 items[] 규격).
 */
public record AdminUserSummaryItem(
    Long userId,
    String loginIdMasked,
    String nameMasked,
    String phoneMasked,
    String status,
    boolean identityVerified,
    boolean primaryAccountSet,
    Instant createdAt
) {
    @Override
    public String toString() {
        return "AdminUserSummaryItem[userId=" + userId
            + ", status=" + status
            + ", identityVerified=" + identityVerified
            + ", primaryAccountSet=" + primaryAccountSet
            + ", createdAt=" + createdAt + "]";
    }
}
