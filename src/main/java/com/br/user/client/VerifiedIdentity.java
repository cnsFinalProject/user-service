package com.br.user.client;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 외부 본인인증 제공자(포트원 등)에서 조회한 본인인증 결과.
 * DB 판단(중복 가입, PIN 재설정 대상 여부 등)은 service 계층에서 수행한다.
 */
public record VerifiedIdentity(
    String identityVerificationId,
    String ci,
    String name,
    LocalDate birthDate,
    String phoneNumber,
    Instant verifiedAt
) {

    @Override
    public String toString() {
        return "VerifiedIdentity[identityVerificationId=" + identityVerificationId
            + ", ci=[REDACTED], name=[REDACTED], birthDate=[REDACTED], phoneNumber=[REDACTED]"
            + ", verifiedAt=" + verifiedAt + "]";
    }
}
