package com.br.user.dto;

import java.time.Instant;

/**
 * API-USR-09 PIN 1회용 승인 토큰 발급 응답 DTO.
 */
public record PinApprovalResponse(
    String approvalToken,
    Instant expiresAt
) {
    @Override
    public String toString() {
        return "PinApprovalResponse[approvalToken=***, expiresAt=" + expiresAt + "]";
    }
}
