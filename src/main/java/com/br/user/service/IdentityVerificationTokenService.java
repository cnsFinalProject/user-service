package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.VerifiedIdentity;
import com.br.user.dto.IdentityVerificationTokenRequest;
import com.br.user.dto.IdentityVerificationTokenResponse;
import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.entity.Member;
import com.br.user.repository.VerificationTokenRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 공용 포트원 본인인증 확인 토큰 발급(API-USR-16) 서비스 (WBS 3.2.4).
 *
 * <p>P1/P2 원칙 준수:
 * <ul>
 *   <li>포트원 본인인증 결과 조회는 반드시 DB 트랜잭션 밖에서 수행한다.</li>
 *   <li>포트원 조회가 503(타임아웃·통신 오류)이면 확인 토큰을 발급하지 않고 거래 ID도 선점하지 않아
 *       같은 {@code identityVerificationId}로 재조회할 수 있다.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IdentityVerificationTokenService {

    /** 1회용 본인인증 확인 토큰 유효 시간 (API 명세서: 5분). */
    public static final Duration VERIFICATION_TOKEN_TTL = Duration.ofMinutes(5);

    /** 포트원 본인인증 완료 시각(verifiedAt) 허용 경과 시간 (10분 초과 시 재인증 필요). */
    public static final Duration MAX_VERIFICATION_AGE = Duration.ofMinutes(10);

    /** 외부 서버(포트원)와의 소폭 시계 오차 허용 상한 (1분). */
    private static final Duration MAX_FUTURE_CLOCK_SKEW = Duration.ofMinutes(1);

    /** 포트원 인증 거래 ID 재사용(Replay) 차단 보관 시간 (24시간). */
    public static final Duration USED_IDENTITY_ID_TTL = Duration.ofHours(24);

    /** API-USR-16에서 허용하는 본인인증 용도 3종. */
    private static final Set<IdentityVerificationPurpose> ALLOWED_PURPOSES = EnumSet.of(
        IdentityVerificationPurpose.FIND_LOGIN_ID,
        IdentityVerificationPurpose.RESET_PASSWORD,
        IdentityVerificationPurpose.RESET_PIN
    );

    private final IdentityVerificationService identityVerificationService;
    private final IdentityVerificationPersistenceService persistenceService;
    private final VerificationTokenRepository verificationTokenRepository;
    private final PiiCryptoService piiCryptoService;
    private final Clock clock;

    /**
     * API-USR-16 / F-USR-04-1·04-2·09 공용 본인인증 확인 토큰 발급.
     *
     * <p>1) 용도·인증 헤더 사전 검증 (RESET_PIN은 로그인 회원 필수)
     * 2) 포트원 V2 결과 재조회 (트랜잭션 밖, 503 시 재조회 허용)
     * 3) CI 해시 변환 및 목적별 본인 대조 (불일치 시 403 IDENTITY_MISMATCH)
     * 4) 거래 ID 1회 사용 선점(Valkey) + 회원 존재 시 tb_onslf_cert_l 감사 이력 저장
     * 5) 용도에 묶인 5분 1회용 확인 토큰 발급 및 마스킹 본인 정보 반환
     */
    public IdentityVerificationTokenResponse issueVerificationToken(
        String rawUserId,
        IdentityVerificationTokenRequest request
    ) {
        IdentityVerificationPurpose purpose = request.purpose();
        if (purpose == null || !ALLOWED_PURPOSES.contains(purpose)) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }

        Long authenticatedMemberSn = null;
        if (purpose == IdentityVerificationPurpose.RESET_PIN) {
            authenticatedMemberSn = parseRequiredMemberSn(rawUserId);
        }

        String identityVerificationId = request.identityVerificationId().strip();

        // P1/P2: 트랜잭션 밖에서 포트원 재조회 (503 시 거래 ID 미선점 → 동일 ID 재조회 가능)
        VerifiedIdentity verified = identityVerificationService.verifyForRecovery(identityVerificationId);
        Instant now = Instant.now(clock);
        validateVerificationFreshness(verified.verifiedAt(), now);

        String ciHash = piiCryptoService.hashCi(verified.ci());

        // 목적별 회원 대조 (타인 인증 ID 시도 시 거래 ID를 선점하기 전에 403 차단)
        Long targetMemberSn = resolveAndValidateTargetMember(
            purpose,
            authenticatedMemberSn,
            request.loginId(),
            ciHash
        );

        // Replay 차단: Valkey 선점 + 회원 존재 시 DB 감사 이력(유니크 제약) 저장
        if (!verificationTokenRepository.claimIdentityVerificationId(identityVerificationId, USED_IDENTITY_ID_TTL)) {
            log.warn("이미 사용된 포트원 본인인증 거래 ID 재사용이 차단되었습니다. purpose={}", purpose);
            throw new BusinessException(UserErrorCode.IDENTITY_NOT_VERIFIED);
        }

        if (targetMemberSn != null) {
            persistenceService.recordVerificationSuccess(
                targetMemberSn,
                purpose,
                identityVerificationId,
                verified.verifiedAt(),
                now
            );
        }

        String verificationToken = verificationTokenRepository.issue(
            purpose,
            ciHash,
            targetMemberSn,
            now,
            VERIFICATION_TOKEN_TTL
        );

        return new IdentityVerificationTokenResponse(
            verificationToken,
            verified.name(),
            PersonalInfoMasker.maskBirthDate(verified.birthDate()),
            PersonalInfoMasker.maskPhone(verified.phoneNumber())
        );
    }

    private Long resolveAndValidateTargetMember(
        IdentityVerificationPurpose purpose,
        Long authenticatedMemberSn,
        String loginId,
        String ciHash
    ) {
        if (purpose == IdentityVerificationPurpose.RESET_PIN) {
            Member member = persistenceService.findActiveMemberById(authenticatedMemberSn)
                .orElseThrow(() -> new BusinessException(UserErrorCode.IDENTITY_MISMATCH));
            if (!ciHash.equals(member.getCiHash())) {
                throw new BusinessException(UserErrorCode.IDENTITY_MISMATCH);
            }
            return member.getSn();
        }

        if (purpose == IdentityVerificationPurpose.RESET_PASSWORD && loginId != null && !loginId.isBlank()) {
            Member member = persistenceService.findActiveLocalMemberByLoginId(loginId.strip())
                .orElseThrow(() -> new BusinessException(UserErrorCode.IDENTITY_MISMATCH));
            if (!ciHash.equals(member.getCiHash())) {
                throw new BusinessException(UserErrorCode.IDENTITY_MISMATCH);
            }
            return member.getSn();
        }

        return persistenceService.findActiveMemberByCiHash(ciHash)
            .map(Member::getSn)
            .orElse(null);
    }

    private void validateVerificationFreshness(Instant verifiedAt, Instant now) {
        if (verifiedAt == null
            || verifiedAt.isBefore(now.minus(MAX_VERIFICATION_AGE))
            || verifiedAt.isAfter(now.plus(MAX_FUTURE_CLOCK_SKEW))) {
            log.warn("유효 시간(10분)을 초과하거나 비정상 시각인 본인인증 결과입니다.");
            throw new BusinessException(UserErrorCode.IDENTITY_NOT_VERIFIED);
        }
    }

    private static Long parseRequiredMemberSn(String rawUserId) {
        if (rawUserId == null || rawUserId.isBlank()) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        try {
            long parsed = Long.parseLong(rawUserId.strip());
            if (parsed <= 0) {
                throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
    }
}
