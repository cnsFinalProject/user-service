package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.user.client.IdentityVerificationClient;
import com.br.user.client.IdentityVerificationRejectedException;
import com.br.user.client.VerifiedIdentity;
import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.repository.IdentityVerificationTicket;
import com.br.user.repository.IdentityVerificationTicketRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 회원가입 · 아이디 찾기 · 비밀번호 재설정 · PIN 재설정 · 서명자 확인(INT-USR-04)이 공유하는 본인인증 서비스.
 *
 * <p>1단계: 추측 불가능한 {@code identityVerificationId}를 발급하고 Valkey에 목적·소유자를 바인딩한다.
 * <p>5단계: {@link IdentityVerificationClient}로 포트원 결과를 재조회하고, 거절 예외를 {@code 422 IDENTITY_NOT_VERIFIED}로 변환한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IdentityVerificationService {

    /** 서버 발급 본인인증 ID 기본 유효 시간 (10분). 가입용은 예약 잔여 TTL과 10분 중 짧은 값을 사용한다. */
    public static final Duration DEFAULT_TICKET_TTL = Duration.ofMinutes(10);

    private final IdentityVerificationClient identityVerificationClient;
    private final IdentityVerificationTicketRepository ticketRepository;
    private final Clock clock;

    /**
     * API-USR-04 회원가입용 본인인증 ID를 발급하고 Valkey에 목적(SIGNUP)·가입 요청(signupId)을 바인딩한다.
     * 이미 유효한 활성 티켓이 있으면 동일 ID를 멱등 반환하며, 가입 예약이 만료되었으면 410 SIGNUP_EXPIRED를 던진다.
     */
    public String issueForSignup(String signupId) {
        String candidateId = generateIdentityVerificationId();
        return ticketRepository.issueSignupTicket(signupId, candidateId, Instant.now(clock), DEFAULT_TICKET_TTL)
            .orElseThrow(() -> new BusinessException(UserErrorCode.SIGNUP_EXPIRED));
    }

    /**
     * 아이디 찾기·비밀번호 재설정·PIN 재설정 등 공용 본인인증 ID를 발급하고 Valkey에 목적·소유자를 바인딩한다.
     */
    public IdentityVerificationTicket issueGeneral(IdentityVerificationPurpose purpose, String ownerId) {
        String ticketId = generateIdentityVerificationId();
        return ticketRepository.issueGeneralTicket(ticketId, purpose, ownerId, Instant.now(clock), DEFAULT_TICKET_TTL);
    }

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

    /**
     * 공용 본인인증 확인 토큰 발급(API-USR-16)용 포트원 결과 조회 (트랜잭션 밖 호출).
     * 응답에 실명·생년월일·휴대폰 마스킹 및 CI 대조가 모두 필요하므로 필수 필드가 누락되면 422 IDENTITY_NOT_VERIFIED를 던진다.
     */
    public VerifiedIdentity verifyForRecovery(String identityVerificationId) {
        return verifyWithFullProfile(identityVerificationId, "공용 본인인증");
    }

    /**
     * 회원가입(API-USR-05)용 본인인증 조회 (트랜잭션 밖 호출).
     * 공용 조회 결과에 가입 필수 정보(ci, 실명, 생년월일, 휴대폰 번호, 인증 시각)가 모두 존재해야 통과한다.
     */
    public VerifiedIdentity verifyForSignup(String identityVerificationId) {
        return verifyWithFullProfile(identityVerificationId, "회원가입 본인인증");
    }

    private VerifiedIdentity verifyWithFullProfile(String identityVerificationId, String contextLabel) {
        VerifiedIdentity verified = verify(identityVerificationId);
        if (verified == null
            || isBlank(verified.ci())
            || isBlank(verified.name())
            || verified.birthDate() == null
            || isBlank(verified.phoneNumber())
            || verified.verifiedAt() == null) {
            log.warn("{} 응답에 필수 본인 정보가 누락되었습니다.", contextLabel);
            throw new BusinessException(UserErrorCode.IDENTITY_NOT_VERIFIED);
        }
        return verified;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 개인정보를 포함하지 않는 35자 길이의 고유 본인인증 ID를 생성한다 (`tb_onslf_cert_l.offr_dlng_id` VARCHAR(64) 이내).
     */
    static String generateIdentityVerificationId() {
        return "iv_" + UUID.randomUUID().toString().replace("-", "");
    }
}
