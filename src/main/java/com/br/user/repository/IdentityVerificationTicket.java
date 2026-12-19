package com.br.user.repository;

import com.br.user.entity.IdentityVerificationPurpose;
import java.time.Instant;

/**
 * Valkey에 저장되는 서버 발급 본인인증 ID 티켓 정보.
 * 목적(purpose)과 소유자(ownerId)에 바인딩해 타인의 인증 ID 재사용 및 목적 위변조를 차단한다.
 */
public record IdentityVerificationTicket(
    String identityVerificationId,
    IdentityVerificationPurpose purpose,
    String ownerId,
    Instant issuedAt,
    Instant expiresAt
) {
}
