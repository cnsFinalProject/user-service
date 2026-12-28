package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.ResolvedPrimaryAccount;
import com.br.user.client.TradeAccountClient;
import com.br.user.dto.CompleteSignupRequest;
import com.br.user.dto.CompleteSignupResponse;
import com.br.user.dto.TokenPair;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.entity.TermsCode;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * API-USR-08 가입 완료(주계좌 확정 · 오픈뱅킹 동의 · PIN 설정 · PENDING → ACTIVE · USER 세션 승격) 서비스.
 *
 * <p>실행 순서:
 * 1) X-User-Id · X-Session-Id 및 현재 ONBOARDING 세션 사전 검증 (401)
 * 2) 회원 상태(PENDING · 7일 유효), PIN 정책(422 PIN_POLICY / PIN_CONFIRM_MISMATCH),
 *    오픈뱅킹 약관 2종(422 CONSENT_REQUIRED / TERMS_VERSION_MISMATCH),
 *    계좌 후보·본인 명의(422 ACCOUNT_NOT_CANDIDATE / ACCOUNT_OWNER_MISMATCH) 검증
 * 3) 트랜잭션 밖에서 PIN BCrypt 해시 · 계좌 암호화/해시 · 신규 USER 토큰 사전 서명
 * 4) 회원 생애주기 분산 락 획득 후 [ONBOARDING 세션 재확인 → 락 소유권 확인 → 단일 DB 트랜잭션 ACTIVE 확정]
 * 5) Valkey Lua CAS로 기존 ONBOARDING sid 일치 시에만 USER 세션 원자 승격 (불일치 401, 장애 503)
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SignupCompleteService {

    /** PENDING 가입 대기 유효 기한: 7일 */
    private static final Duration PENDING_EXPIRATION = Duration.ofDays(7);

    /** 정식 USER Access Token 유효 기한: 15분 */
    private static final Duration USER_ACCESS_TTL = Duration.ofMinutes(15);

    /** 정식 USER Refresh Token 유효 기한: 14일 */
    private static final Duration USER_REFRESH_TTL = Duration.ofDays(14);

    /** 동일 회원 ONBOARDING 재발급(API-USR-05)과 가입 완료(API-USR-08) 직렬화 락 TTL */
    private static final Duration MEMBER_LIFECYCLE_LOCK_TTL = Duration.ofSeconds(15);

    private final MemberRepository memberRepository;
    private final MemberSessionRepository memberSessionRepository;
    private final TermsCatalog termsCatalog;
    private final TradeAccountClient tradeAccountClient;
    private final PiiCryptoService piiCryptoService;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenIssuer jwtTokenIssuer;
    private final SignupCompletePersistenceService persistenceService;
    private final Clock clock;

    public CompleteSignupResponse completeSignup(
        String rawUserId,
        String rawSessionId,
        CompleteSignupRequest request
    ) {
        return completeSignup(rawUserId, rawSessionId, null, request);
    }

    public CompleteSignupResponse completeSignup(
        String rawUserId,
        String rawSessionId,
        String rawDeviceId,
        CompleteSignupRequest request
    ) {
        // 1단계: 헤더 및 현재 ONBOARDING 세션 사전 검증
        Long memberSn = parseMemberSn(rawUserId);
        String currentOnboardingSid = parseSessionId(rawSessionId);

        try {
            if (!memberSessionRepository.isOnboardingSessionActive(memberSn, currentOnboardingSid)) {
                throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
            }
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }

        // 2단계: 회원 상태·기한, PIN 정책, 오픈뱅킹 동의 2종, 계좌 후보·예금주 실명 검증 (트랜잭션 밖)
        Instant now = Instant.now(clock);
        Member member = memberRepository.findById(memberSn)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.UNAUTHENTICATED));
        validatePendingMember(member, now);

        validatePin(request.pin(), request.pinConfirm(), member);
        Map<TermsCode, String> validatedConsents = termsCatalog.validateOpenBankingAgreements(request.consents());

        ResolvedPrimaryAccount resolvedAccount = tradeAccountClient
            .resolveAccountForPrimary(memberSn, request.candidateId().strip())
            .orElseThrow(() -> new BusinessException(UserErrorCode.ACCOUNT_NOT_CANDIDATE));

        if (!AccountHolderMatcher.isSameHolderName(member.getRlnm(), resolvedAccount.holderName())) {
            throw new BusinessException(UserErrorCode.ACCOUNT_OWNER_MISMATCH);
        }

        // 3단계: DB 트랜잭션 밖에서 PIN BCrypt 해시 · 계좌 암호화/해시 · 신규 USER 토큰 사전 서명
        String pinHash = passwordEncoder.encode(request.pin());
        // INT-TR-01은 원문을 제공하지 않으므로 표시값이 같은 계좌도 핀테크이용번호로 구분한다.
        String accountNumber = resolvedAccount.accountNumber();
        boolean hasOriginal = accountNumber != null && !accountNumber.isBlank();
        byte[] accountNumberEnc = hasOriginal
            ? piiCryptoService.encryptAccountNumber(accountNumber)
            : piiCryptoService.encryptMaskedAccountNumber(resolvedAccount.maskedNumber());
        String accountNumberHash = hasOriginal
            ? piiCryptoService.hashAccountNumber(accountNumber)
            : piiCryptoService.hashFintechUseNum(resolvedAccount.fintechUseNum());

        Instant issueNow = Instant.now(clock);
        String newUserSid = UUID.randomUUID().toString();
        TokenPair userTokens = jwtTokenIssuer.issueUserTokens(
            memberSn,
            newUserSid,
            issueNow,
            USER_ACCESS_TTL,
            USER_REFRESH_TTL
        );
        String newRefreshTokenHash = jwtTokenIssuer.hashRefreshToken(userTokens.refreshToken());

        // 4단계: 회원 생애주기 분산 락 안에서 [세션 재확인 → 락 소유권 확인 → 단일 DB 트랜잭션 확정 → USER 승격] 직렬화
        String memberLockToken = UUID.randomUUID().toString();
        final boolean lockAcquired;
        try {
            lockAcquired = memberSessionRepository.acquireMemberLifecycleLock(
                memberSn,
                memberLockToken,
                MEMBER_LIFECYCLE_LOCK_TTL
            );
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!lockAcquired) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }

        try {
            try {
                if (!memberSessionRepository.isOnboardingSessionActive(memberSn, currentOnboardingSid)) {
                    throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
                }
                if (!memberSessionRepository.isMemberLifecycleLockHeldBy(memberSn, memberLockToken)) {
                    throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
                }
            } catch (DataAccessException e) {
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }

            Instant commitNow = Instant.now(clock);
            persistenceService.activateMemberWithPrimaryAccount(
                memberSn,
                pinHash,
                resolvedAccount,
                accountNumberEnc,
                accountNumberHash,
                validatedConsents,
                commitNow,
                PENDING_EXPIRATION
            );

            // 5단계: DB 커밋 후 별도 경계에서 Valkey Lua CAS로 ONBOARDING → USER 세션 원자 승격
            final boolean promoted;
            try {
                promoted = rawDeviceId == null
                    ? memberSessionRepository.promoteOnboardingToUser(
                        memberSn,
                        currentOnboardingSid,
                        newUserSid,
                        newRefreshTokenHash,
                        userTokens.refreshTokenExpiresAt(),
                        commitNow
                    )
                    : memberSessionRepository.promoteOnboardingToUser(
                        memberSn,
                        currentOnboardingSid,
                        newUserSid,
                        newRefreshTokenHash,
                        rawDeviceId,
                        userTokens.refreshTokenExpiresAt(),
                        commitNow
                    );
            } catch (DataAccessException e) {
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }

            if (!promoted) {
                throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
            }

            return new CompleteSignupResponse("ACTIVE", userTokens);
        } finally {
            releaseMemberLifecycleLockSafely(memberSn, memberLockToken);
        }
    }

    private void releaseMemberLifecycleLockSafely(Long memberSn, String lockToken) {
        try {
            memberSessionRepository.releaseMemberLifecycleLock(memberSn, lockToken);
        } catch (DataAccessException e) {
            log.warn("회원 생애주기 락 해제 중 Valkey 오류 발생 (TTL 만료로 자동 해제 예정): memberSn={}", memberSn, e);
        }
    }

    private static void validatePendingMember(Member member, Instant now) {
        Instant pendingCutoff = now.minus(PENDING_EXPIRATION);
        MemberStatus status = member.getSttsCd();
        if (status == MemberStatus.ACTIVE) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        if (status == MemberStatus.EXPIRED || member.isPendingExpired(pendingCutoff)) {
            throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
        }
        if (status != MemberStatus.PENDING) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
    }

    private static void validatePin(String pin, String pinConfirm, Member member) {
        if (!PinPolicyValidator.isValid(pin, member.getBrdt())) {
            throw new BusinessException(UserErrorCode.PIN_POLICY);
        }
        if (!pin.equals(pinConfirm)) {
            throw new BusinessException(UserErrorCode.PIN_CONFIRM_MISMATCH);
        }
    }

    private static Long parseMemberSn(String rawUserId) {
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

    private static String parseSessionId(String rawSessionId) {
        if (rawSessionId == null || rawSessionId.isBlank()) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        return rawSessionId.strip();
    }
}
