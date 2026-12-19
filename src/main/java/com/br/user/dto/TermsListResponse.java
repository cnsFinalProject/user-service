package com.br.user.dto;

import java.util.List;

/** API-USR-03 GET /api/v1/terms 응답 DTO */
public record TermsListResponse(
    List<TermsItemResponse> items
) {
}
