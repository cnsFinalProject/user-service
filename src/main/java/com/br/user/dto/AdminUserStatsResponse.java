package com.br.user.dto;

/**
 * INT-USR-07 관리자 가입 회원 수 통계(GET /internal/admin/users/stats) 응답 DTO.
 */
public record AdminUserStatsResponse(
    long members
) {
}
