package com.br.user.client;

import java.time.Instant;

/**
 * API-USR-08 대표계좌 저장(tb_mbr_bacnt_m)을 위해 trade-service에서 확인된 계좌 상세 모델.
 * accountNumber 원문은 암호화·해시 저장에만 사용하며 로그나 응답에 절대 노출하지 않는다.
 */
public record ResolvedPrimaryAccount(
    String accountRef,
    String bankCode,
    String bankName,
    String productName,
    String maskedNumber,
    String holderName,
    String fintechUseNum,
    String accountNumber,
    Instant verifiedAt
) {
    @Override
    public String toString() {
        return "ResolvedPrimaryAccount[accountRef=" + accountRef
            + ", bankCode=" + bankCode
            + ", maskedNumber=" + maskedNumber
            + ", accountNumber=***]";
    }
}
