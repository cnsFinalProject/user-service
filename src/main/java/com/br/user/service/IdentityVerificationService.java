package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.user.client.IdentityVerificationClient;
import com.br.user.client.IdentityVerificationRejectedException;
import com.br.user.client.VerifiedIdentity;
import com.br.user.entity.IdentityVerificationPurpose;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 회원가입 · 아이디 찾기 · 비밀번호 재설정 · PIN 재설정 · 서명자 확인(INT-USR-04)이 공유하는 본인인증 서비스.
 * IdentityVerificationClient로 인증 결과를 조회하고, 인증 실패 예외를 API 명세 오류 코드(IDENTITY_NOT_VERIFIED, 422)로 변환한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IdentityVerificationService {

    private final IdentityVerificationClient identityVerificationClient;

    /**
     * 공용 본인인증 단건 조회 (INT-USR-04 등 ci·verifiedAt만 필요한 호출 포함).
     * 인증 미완료·404·필수 식별값 누락은 {@link UserErrorCode#IDENTITY_NOT_VERIFIED}(422)로 변환한다.
     */
    public VerifiedIdentity verify(String identityVerificationId) {
        try {
            return identityVerificationClient.verify(identityVerificationId);
        } catch (IdentityVerificationRejectedException e) {
            log.warn("본인인증 검증이 거절되었습니다. reason={}", e.getReason());
            throw new BusinessException(UserErrorCode.IDENTITY_NOT_VERIFIED);
        }
    }

    public VerifiedIdentity verifyForSignup(String identityVerificationId) {
        // TODO: WBS 3.2.1 — 외부 호출(트랜잭션 밖) 후 성년 · 회원가입 필수 정보 · 인증 결과 재사용 차단 검증 추가
        return verify(identityVerificationId);
    }

    public String issueVerificationToken(String identityVerificationId, IdentityVerificationPurpose purpose) {
        // TODO: WBS 3.2.4 — API-USR-16 용도별 5분 1회용 확인 토큰 발급 (Valkey)
        throw new UnsupportedOperationException("TODO: issueVerificationToken 구현 예정");
    }
}
