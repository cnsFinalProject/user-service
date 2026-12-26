package com.br.user.dto;

import java.util.List;

/**
 * contract-service INT-CTR-01 (GET /internal/users/{userId}/active-contracts) 응답 DTO.
 */
public record ActiveContractsResponse(
    Integer count,
    List<OpenContractItem> contracts
) {
}
