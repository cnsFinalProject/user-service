package com.br.user.client;

/**
 * trade-service 내부 계좌 후보 조회(INT-TR-01) 응답 모델.
 * - holderName: 본인 실명 대조(API-USR-08)용 (클라이언트 AccountView에는 미노출)
 * - fintechUseNum: 주계좌 저장(tb_mbr_bacnt_m.fntc_utztn_no) 및 송금용 주계좌(INT-USR-05)용 (AccountView에는 미노출)
 */
public record TradeAccountCandidate(
    String accountRef,
    String bankCode,
    String bankName,
    String productName,
    String maskedNumber,
    String holderName,
    String fintechUseNum
) {
}
