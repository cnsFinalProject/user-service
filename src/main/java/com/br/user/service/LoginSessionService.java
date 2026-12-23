package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.LoginResponse;
import com.br.user.dto.TokenPair;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.event.SessionReplacedEventPublisher;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.MemberSessionRepository.SessionSnapshot;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * 일반 로그인(API-USR-11)과 카카오 로그인(API-USR-14)이 공통으로 사용하는 세션 발급 파이프라인.
 *
 * <p>실행 순서:
 * 1) 회원 생애주기 분산 락({@code member:lifecycle:lock:{memberSn}}) 획득
 * 2) 락 안에서 {@code tb_mbr_m} 최신 상태 재조회 및 상태별 분기(WITHDRAWN/SUSPENDED 403, 만료 PENDING 410)
 * 3) RS256 JWT({@code USER} 또는 {@code ONBOARDING}) 사전 서명 및 기존 세션 스냅샷 조회
 * 4) 락 소유권 재확인 → DB {@code last_lgn_dt} 갱신 커밋 → Valkey Lua CAS 세션 원자 교체
 * 5) 다른 기기 세션 교체 성공 확인 후 {@code EVT-12(session-replaced)} 발행 → 락 안전 해제
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoginSessionService {

    /** PENDING 가입 대기 유효 기한: 7일 */
    private static final Duration PENDING_EXPIRATION = Duration.ofDays(7);

    /** ONBOARDING Access Token 최대 유효 기한: 15분 */
    private static final Duration ONBOARDING_ACCESS_TTL = Duration.ofMinutes(15);

    /** 정식 USER Access Token 유효 기한: 15분 */
    private static final Duration USER_ACCESS_TTL = Duration.ofMinutes(15);

    /** 정식 USER Refresh Token 유효 기한: 14일 */
    private static final Duration USER_REFRESH_TTL = Duration.ofDays(14);

    /** 동일 회원 생애주기 직렬화 락 TTL (API-USR-05 · 08과 공유) */
    private static final Duration MEMBER_LIFECYCLE_LOCK_TTL = Duration.ofSeconds(15);

    /** 만료 임박 ONBOARDING 토큰 발급 방지를 위한 최소 잔여 여유 시간 */
    private static final Duration MIN_REMAINING_ONBOARDING_TTL = Duration.ofSeconds(1);

    private final MemberRepository memberRepository;
    private final MemberSessionRepository memberSessionRepository;
    private final LoginPersistenceService loginPersistenceService;
    private final JwtTokenIssuer jwtTokenIssuer;
    private final SessionReplacedEventPublisher sessionReplacedEventPublisher;
    private final Clock clock;

    /**
     * 신원 검증이 완료된 회원에 대해 단일 기기 세션을 발급·교체하고 공통 {@link LoginResponse}를 반환한다.
     *
     * @param memberSn     인증된 회원 일련번호
     * @param credentialSn 로그인에 사용된 인증 수단 행 일련번호(LOCAL 또는 KAKAO)
     * @param rawDeviceId  앱이 전달한 X-Device-Id 헤더 값 (없으면 빈 문자열 처리)
     * @param allowPending PENDING 회원 로그인 허용 여부 (일반 로그인 true, 카카오 로그인 false)
     */
    public LoginResponse issueSession(
        Long memberSn,
        Long credentialSn,
        String rawDeviceId,
        boolean allowPending
    ) {
        String normalizedDeviceId = MemberSessionRepository.normalizeDeviceId(rawDeviceId);
        String lockToken = UUID.randomUUID().toString();

        final boolean lockAcquired;
        try {
            lockAcquired = memberSessionRepository.acquireMemberLifecycleLock(
                memberSn,
                lockToken,
                MEMBER_LIFECYCLE_LOCK_TTL
            );
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!lockAcquired) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }

        try {
            Instant now = Instant.now(clock);
            Member member = memberRepository.findById(memberSn)
                .orElseThrow(() -> new BusinessException(UserErrorCode.LOGIN_FAILED));

            MemberStatus status = member.getSttsCd();
            if (status == MemberStatus.WITHDRAWN) {
                throw new BusinessException(UserErrorCode.ACCOUNT_WITHDRAWN);
            }
            if (status == MemberStatus.SUSPENDED) {
                throw new BusinessException(UserErrorCode.ACCOUNT_SUSPENDED);
            }
            if (status == MemberStatus.EXPIRED) {
                throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
            }

            final String tokenType;
            final String responseStatus;
            final String nextStep;
            final String newSessionId = UUID.randomUUID().toString();
            final TokenPair tokens;

            if (status == MemberStatus.PENDING) {
                if (!allowPending) {
                    throw new BusinessException(CommonErrorCode.FORBIDDEN);
                }
                Instant pendingCutoff = now.minus(PENDING_EXPIRATION);
                Instant pendingExpiresAt = member.getCrtDt().plus(PENDING_EXPIRATION);
                if (member.isPendingExpired(pendingCutoff)) {
                    boolean expired = loginPersistenceService.expirePendingMember(memberSn, pendingCutoff, now);
                    if (expired) {
                        throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
                    }
                    // 동시 가입 완료로 이미 ACTIVE 전환되었을 수 있으므로 재시도 유도
                    throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
                }
                if (!pendingExpiresAt.isAfter(now.plus(MIN_REMAINING_ONBOARDING_TTL))) {
                    // 1초 미만 만료 임박 구간은 토큰 발급 대신 만료로 안내
                    throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
                }

                Instant maxAccessExpiresAt = now.plus(ONBOARDING_ACCESS_TTL);
                Instant accessExpiresAt = pendingExpiresAt.isBefore(maxAccessExpiresAt)
                    ? pendingExpiresAt
                    : maxAccessExpiresAt;

                tokenType = "ONBOARDING";
                responseStatus = "PENDING";
                nextStep = "ACCOUNT";
                tokens = jwtTokenIssuer.issueOnboardingTokens(
                    memberSn,
                    newSessionId,
                    now,
                    accessExpiresAt,
                    pendingExpiresAt
                );
            } else if (status == MemberStatus.ACTIVE) {
                tokenType = "USER";
                responseStatus = "ACTIVE";
                nextStep = "NONE";
                tokens = jwtTokenIssuer.issueUserTokens(
                    memberSn,
                    newSessionId,
                    now,
                    USER_ACCESS_TTL,
                    USER_REFRESH_TTL
                );
            } else {
                throw new BusinessException(CommonErrorCode.FORBIDDEN);
            }

            String newRefreshTokenHash = jwtTokenIssuer.hashRefreshToken(tokens.refreshToken());

            // 기존 활성 세션 스냅샷 조회 및 다른 기기 교체 여부 판정
            final Optional<SessionSnapshot> previousSession;
            try {
                previousSession = memberSessionRepository.findSession(memberSn);
                if (!memberSessionRepository.isMemberLifecycleLockHeldBy(memberSn, lockToken)) {
                    throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
                }
            } catch (DataAccessException e) {
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }

            String expectedPreviousSid = previousSession.map(SessionSnapshot::sid).orElse("");
            String previousDeviceId = previousSession.map(SessionSnapshot::deviceId).orElse("");
            boolean replacedOtherDevice = isOtherDeviceReplacement(
                previousSession.isPresent(),
                previousDeviceId,
                normalizedDeviceId
            );

            // Valkey 기존 sid 조건부(CAS) + USER 비덮어쓰기 원자 교체 (DB 갱신 전에 확정해 503 시 last_lgn_dt 오염 방지)
            Instant commitNow = Instant.now(clock);
            if (!tokens.refreshTokenExpiresAt().isAfter(commitNow)) {
                throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
            }
            final long replaceResult;
            try {
                replaceResult = memberSessionRepository.replaceSessionCas(
                    memberSn,
                    expectedPreviousSid,
                    newSessionId,
                    newRefreshTokenHash,
                    tokenType,
                    normalizedDeviceId,
                    tokens.refreshTokenExpiresAt(),
                    commitNow
                );
            } catch (DataAccessException e) {
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }

            if (replaceResult != 1L) {
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }

            // Valkey 세션 교체 성공 확인 후 DB 최종 로그인 시각 기록 및 EVT-12 발행
            try {
                loginPersistenceService.recordLastLogin(credentialSn, commitNow);
            } catch (DataAccessException e) {
                log.warn("로그인 최종 시각(last_lgn_dt) 갱신 실패 (세션 교체는 완료됨): memberSn={}", memberSn, e);
            }

            // Valkey 세션 교체 성공 확인 후에만 다른 기기 교체 이벤트(EVT-12) 발행
            if (replacedOtherDevice) {
                try {
                    sessionReplacedEventPublisher.publishSessionReplaced(
                        memberSn,
                        expectedPreviousSid,
                        newSessionId,
                        previousDeviceId,
                        normalizedDeviceId,
                        commitNow
                    );
                } catch (RuntimeException e) {
                    log.warn("EVT-12 session-replaced 발행 중 오류 발생 (로그인 세션 교체는 완료됨): memberSn={}", memberSn, e);
                }
            }

            return new LoginResponse(tokens, responseStatus, nextStep, replacedOtherDevice);
        } finally {
            releaseMemberLifecycleLockSafely(memberSn, lockToken);
        }
    }

    /**
     * 기존 활성 세션이 있고 양쪽 기기 식별자가 명확히 다를 때만 다른 기기 교체로 판정한다.
     * 기존 세션에 deviceId가 비어 있거나(구버전 세션) 요청 헤더가 비어 있으면 false로 폴백한다.
     */
    static boolean isOtherDeviceReplacement(
        boolean hasPreviousSession,
        String previousDeviceId,
        String newDeviceId
    ) {
        if (!hasPreviousSession) {
            return false;
        }
        if (previousDeviceId == null || previousDeviceId.isBlank()
            || newDeviceId == null || newDeviceId.isBlank()) {
            return false;
        }
        return !previousDeviceId.equals(newDeviceId);
    }

    private void releaseMemberLifecycleLockSafely(Long memberSn, String lockToken) {
        try {
            memberSessionRepository.releaseMemberLifecycleLock(memberSn, lockToken);
        } catch (DataAccessException e) {
            log.warn("회원 생애주기 락 해제 중 Valkey 오류 발생 (TTL 만료로 자동 해제 예정): memberSn={}", memberSn, e);
        }
    }
}
