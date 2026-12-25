package com.br.user.dto;

/**
 * INT-USR-03 PIN 승인 토큰 소비 응답 DTO.
 *
 * @param valid  승인 유효 여부
 * @param reason 거절 사유 (valid=true이면 null)
 */
public record ConsumePinApprovalResponse(
    boolean valid,
    String reason
) {
}
