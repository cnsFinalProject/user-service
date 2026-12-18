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

    public void checkLoginIdAvailability(String loginId) {
        // TODO: WBS 3.2.1 — API-USR-01 DB + Valkey 예약 중복 확인 후 API 명세 응답 DTO 반환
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
        // TODO: WBS 3.2.1 — API-USR-05 구현 및 테스트 항목:
        //  1) SIGNUP 가입 요청 토큰과 identityVerificationId 1:1 연결 검증
        //  2) 포트원 본인인증 조회(트랜잭션 밖) · 인증 완료 여부/CI 유효성 확인 · 인증 결과 재사용 차단
        //  3) 중복 가입(ACTIVE 409 / 유효 PENDING 재개) 판정 후 DB 4개 표 단일 트랜잭션 저장(PENDING)
        identityVerificationService.verifyForSignup(request.identityVerificationId());
        throw new UnsupportedOperationException("TODO: API-USR-05 회원가입 DB 저장 미구현");
    }
}
