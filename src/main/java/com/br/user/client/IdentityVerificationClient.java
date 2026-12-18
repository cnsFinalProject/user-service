package com.br.user.client;

/**
 * 본인인증 외부 연동 인터페이스.
 * 인증 ID로 인증 결과를 조회하는 약속만 정의하며, 실제 포트원 구현체와 개발용 Mock 구현체를 교체할 수 있다.
 */
public interface IdentityVerificationClient {

    VerifiedIdentity verify(String identityVerificationId);
}
