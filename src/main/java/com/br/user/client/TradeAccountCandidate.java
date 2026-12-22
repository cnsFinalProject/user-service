package com.br.user.client;

/**
 * trade-service 내부 계좌 후보 조회 응답 모델.
 */
public record TradeAccountCandidate(
    String accountRef,
    String bankCode,
    String bankName,
    String productName,
    String maskedNumber
) {
}
