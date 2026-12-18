package com.br.user.client;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 포트원 V2 HTTP API를 RestClient로 직접 호출하는 실제 본인인증 구현체.
 */
@Component
@Profile("!local")
public class PortOneIdentityVerificationClient implements IdentityVerificationClient {

    @Override
    public VerifiedIdentity verify(String identityVerificationId) {
        // TODO: WBS 3.2.8 — PortOne V2 GET /identity-verifications/{id} RestClient 호출 (10초 타임아웃)
        throw new UnsupportedOperationException("TODO: PortOneIdentityVerificationClient 구현 예정");
    }
}
