package com.br.user.dto;

import com.br.user.entity.TermsCode;

/** API-USR-03 GET /api/v1/terms 약관 단건 응답 DTO */
public record TermsItemResponse(
    String termsId,
    TermsCode code,
    String title,
    String version,
    boolean required,
    String contentUrl
) {
}
