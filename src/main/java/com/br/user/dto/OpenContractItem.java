package com.br.user.dto;

/**
 * INT-CTR-01 응답 및 API-USR-22 WITHDRAWAL_BLOCKED details.openContracts 항목 DTO.
 * contractNo는 합의 전이면 null일 수 있다.
 */
public record OpenContractItem(
    Long contractId,
    String contractNo,
    String status
) {
}
