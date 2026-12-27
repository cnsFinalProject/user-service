package com.br.user.dto;

/**
 * INT-USR-06 관리자 회원 상세(GET /internal/admin/users?userId=...) 응답 DTO.
 */
public record AdminUserDetailResponse(
    AdminUserDetailItem member
) {
}
