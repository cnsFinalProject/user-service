package com.br.user.dto;

import java.util.List;

/**
 * INT-USR-06 관리자 회원 검색(GET /internal/admin/users?q=...) 응답 DTO (0건 또는 1건).
 */
public record AdminUserSearchResponse(
    List<AdminUserSummaryItem> items
) {
}
