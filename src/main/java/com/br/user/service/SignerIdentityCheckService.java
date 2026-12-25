package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.user.client.VerifiedIdentity;
import com.br.user.dto.CheckIdentityVerificationRequest;
import com.br.user.dto.CheckIdentityVerificationResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * INT-USR-04 / F-CTR-18·28 서명자 포트원 본인인증 CI 대조 서비스 (WBS 3.2.6.2).
 *
 * <p>P1/P2 원칙 준수:
 * <ul>
 *   <li>포트원 본인인증 결과 조회는 반드시 DB 트랜잭션 밖에서 수행한다.</li>
 *   <li>포트원 타임아웃·서버 장애(503 {@code UPSTREAM_UNAVAILABLE})는 실패로 확정하지 않고 503을 그대로 전파한다.</li>
 *   <li>포트원 인증 미완료/404({@code IDENTITY_NOT_VERIFIED}), 유효시간 초과, CI 불일치, 타인·타목적 재사용은
 *       {@code 200 { match: false, verifiedAt: null }}로 응답한다.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SignerIdentityCheckService {

    /** 서명용 포트원 본인인증 완료 시각 허용 경과 시간 (10분). */
    public static final Duration MAX_VERIFICATION_AGE = Duration.ofMinutes(10);

    /** 외부 서버(포트원)와의 소폭 시계 오차 허용 상한 (1분). */
    private static final Duration MAX_FUTURE_CLOCK_SKEW = Duration.ofMinutes(1);

    private final IdentityVerificationService identityVerificationService;
    private final SignerIdentityCheckPersistenceService persistenceService;
    private final PiiCryptoService piiCryptoService;
    private final Clock clock;

    /**
     * 서명용 포트원 인증 거래 ID를 포트원에 재조회해 요청 회원의 CI와 대조한다.
     */
    public CheckIdentityVerificationResponse checkSignerIdentity(CheckIdentityVerificationRequest request) {
        long userId = request.userId();
        String identityVerificationId = request.identityVerificationId().strip();

        // 1단계: ACTIVE 회원의 CI 해시 조회 (없으면 포트원 외부 호출 없이 즉시 match=false)
        Optional<String> memberCiHashOpt = persistenceService.findActiveMemberCiHash(userId);
        if (memberCiHashOpt.isEmpty()) {
            return new CheckIdentityVerificationResponse(false, null);
        }
        String memberCiHash = memberCiHashOpt.get();

        // 2단계: P1/P2 - 트랜잭션 밖에서 포트원 V2 단건 재조회 (503은 그대로 전파, 422 거절만 match=false 변환)
        final VerifiedIdentity verified;
        try {
            verified = identityVerificationService.verify(identityVerificationId);
        } catch (BusinessException e) {
            if (e.getErrorCode() == UserErrorCode.IDENTITY_NOT_VERIFIED) {
                log.warn("서명 본인인증이 포트원에서 완료되지 않았거나 거절되었습니다. userId={}", userId);
                return new CheckIdentityVerificationResponse(false, null);
            }
            throw e;
        }

        if (verified == null || verified.ci() == null || verified.ci().isBlank() || verified.verifiedAt() == null) {
            return new CheckIdentityVerificationResponse(false, null);
        }

        // 3단계: 인증 시각 신선도 검사 (10분 초과·미래 시각 차단)
        Instant now = Instant.now(clock);
        if (!isFresh(verified.verifiedAt(), now)) {
            log.warn("유효 시간(10분)을 초과하거나 비정상 시각인 서명 본인인증 결과입니다. userId={}", userId);
            return new CheckIdentityVerificationResponse(false, null);
        }

        // 4단계: CI 해시 대조
        String verifiedCiHash = piiCryptoService.hashCi(verified.ci());
        if (!memberCiHash.equals(verifiedCiHash)) {
            log.warn("서명 본인인증 CI가 회원 정보와 일치하지 않습니다. userId={}", userId);
            return new CheckIdentityVerificationResponse(false, null);
        }

        // 5단계: tb_onslf_cert_l (SIGN) 감사 이력 기록 및 타 회원·타 목적 재사용(Replay) 차단
        boolean recordedOrRetry = persistenceService.recordOrVerifySignHistory(
            userId,
            memberCiHash,
            identityVerificationId,
            verified.verifiedAt(),
            now
        );
        if (!recordedOrRetry) {
            log.warn("서명 본인인증 이력 검증(회원 상태·CI 변경 또는 타인·타목적 재사용)에 실패했습니다. userId={}", userId);
            return new CheckIdentityVerificationResponse(false, null);
        }

        return new CheckIdentityVerificationResponse(true, verified.verifiedAt());
    }

    private static boolean isFresh(Instant verifiedAt, Instant now) {
        return !verifiedAt.isBefore(now.minus(MAX_VERIFICATION_AGE))
            && !verifiedAt.isAfter(now.plus(MAX_FUTURE_CLOCK_SKEW));
    }
}
