package com.br.user.client;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 로컬 개발 및 테스트용 Mock 본인인증 구현체.
 */
@Component
@Profile({"local", "test"})
public class MockIdentityVerificationClient implements IdentityVerificationClient {

    @Override
    public VerifiedIdentity verify(String identityVerificationId) {
        // TODO: WBS 3.2.1 — 로컬 개발용 가짜 인증 결과 반환 구현
        throw new UnsupportedOperationException("TODO: MockIdentityVerificationClient 구현 예정");
    }
}
