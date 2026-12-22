package com.br.user.dto;

import java.util.List;

/**
 * API-USR-06 GET /api/v1/me/accounts/candidates 응답 DTO.
 */
public record AccountCandidatesResponse(
    List<AccountView> items
) {
}
