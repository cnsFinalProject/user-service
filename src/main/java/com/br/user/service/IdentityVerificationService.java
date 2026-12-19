package com.br.user.service;

import com.br.user.client.IdentityVerificationClient;
import com.br.user.client.VerifiedIdentity;
import com.br.user.entity.IdentityVerificationPurpose;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 회원가입 · 아이디 찾기 · 비밀번호 재설정 · PIN 재설정이 공유하는 본인인증 서비스.
 * IdentityVerificationClient로 인증 결과를 조회하고, 회원 DB 대조 및 확인 토큰 발급/소비를 담당한다.
 */
@Service
@RequiredArgsConstructor
public class IdentityVerificationService {

    private final IdentityVerificationClient identityVerificationClient;

    public VerifiedIdentity verifyForSignup(String identityVerificationId) {
        // TODO(결정필요): WBS 3.2.1 — IdentityVerificationRejectedException을 API 명세 오류 코드(BusinessException)로 변환하고,
        // 외부 호출(트랜잭션 밖) 후 성년 · CI 유효성 및 인증 결과 재사용 차단 검증을 수행한다.
        return identityVerificationClient.verify(identityVerificationId);
    }

    public String issueVerificationToken(String identityVerificationId, IdentityVerificationPurpose purpose) {
        // TODO: WBS 3.2.4 — API-USR-16 용도별 5분 1회용 확인 토큰 발급 (Valkey)
        throw new UnsupportedOperationException("TODO: issueVerificationToken 구현 예정");
    }
}
