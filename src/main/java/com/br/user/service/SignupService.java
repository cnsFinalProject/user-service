package com.br.user.service;

import com.br.user.dto.SignupIdentityRequest;
import com.br.user.dto.SignupStartRequest;
import com.br.user.dto.TermsAgreementRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 회원가입(API-USR-01~05) 업무 규칙 및 트랜잭션 서비스.
 */
@Service
@RequiredArgsConstructor
public class SignupService {

    private final IdentityVerificationService identityVerificationService;

    public boolean checkLoginIdAvailability(String loginId) {
        // TODO: WBS 3.2.1 — API-USR-01 DB + Valkey 예약 중복 확인
        throw new UnsupportedOperationException("TODO: API-USR-01 구현 예정");
    }

    public void startSignup(SignupStartRequest request) {
        // TODO: WBS 3.2.1 — API-USR-02 Valkey 30분 아이디 예약 및 가입 요청 토큰 발급
        throw new UnsupportedOperationException("TODO: API-USR-02 구현 예정");
    }

    public void getTerms(String scope) {
        // TODO: WBS 3.2.1 — API-USR-03 약관 목록 조회 (SIGNUP / OPENBANKING)
        throw new UnsupportedOperationException("TODO: API-USR-03 구현 예정");
    }

    public void agreeTerms(TermsAgreementRequest request) {
        // TODO: WBS 3.2.1 — API-USR-04 필수 약관 3종 검증 및 identityVerificationId 발급
        throw new UnsupportedOperationException("TODO: API-USR-04 구현 예정");
    }

    public void completeIdentityVerification(SignupIdentityRequest request) {
        // TODO: WBS 3.2.1 — API-USR-05 본인인증 조회(트랜잭션 밖) → CI 판정 → DB 4개 표 저장(PENDING)
        identityVerificationService.verifyForSignup(request.identityVerificationId());
    }
}
