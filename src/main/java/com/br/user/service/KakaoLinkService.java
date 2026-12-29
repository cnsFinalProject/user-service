package com.br.user.service;

import com.br.common.auth.AuthUser;
import com.br.common.auth.UserRole;
import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.KakaoOAuthClient;
import com.br.user.config.KakaoProperties;
import com.br.user.dto.KakaoLinkRequest;
import com.br.user.dto.KakaoLinkResponse;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.MemberSessionRepository.SessionSnapshot;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class KakaoLinkService {

    /** 동일 회원 생애주기 직렬화 락 TTL (로그인·비밀번호 변경·탈퇴와 공유) */
    private static final Duration MEMBER_LIFECYCLE_LOCK_TTL = Duration.ofSeconds(15);

    private final KakaoOAuthClient kakaoOAuthClient;
    private final KakaoProperties kakaoProperties;
    private final KakaoLinkPersistenceService persistence;
    private final MemberSessionRepository memberSessionRepository;

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public KakaoLinkResponse link(AuthUser user, String rawSessionId, KakaoLinkRequest request) {
        if (user.role() != UserRole.USER) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        if (rawSessionId == null || rawSessionId.isBlank()) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        if (!kakaoProperties.isAllowedRedirectUri(request.redirectUri())) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
        String currentSid = rawSessionId.strip();

        // 1단계: 외부 호출 전 현재 세션 일치 및 연동 가능 상태 사전 검증
        validateCurrentSessionOrThrow(user.userId(), currentSid);
        persistence.checkLinkable(user.userId());

        // 2단계: DB 트랜잭션·생애주기 락 밖에서 카카오 일회용 인가 코드 교환
        String kakaoUserId = kakaoOAuthClient.fetchKakaoUserId(request.authorizationCode(), request.redirectUri());

        // 3단계: 회원 생애주기 분산 락 안에서 현재 세션 재검증 후 DB 저장 (외부 호출 중 세션 교체·로그아웃 경합 차단)
        String lockToken = UUID.randomUUID().toString();
        acquireLifecycleLockOrThrow(user.userId(), lockToken);
        try {
            validateCurrentSessionOrThrow(user.userId(), currentSid);
            ensureLifecycleLockHeldOrThrow(user.userId(), lockToken);
            persistence.saveLink(user.userId(), kakaoUserId);
        } catch (QueryTimeoutException | TransactionTimedOutException e) {
            log.warn("카카오 계정 연동 DB 트랜잭션 타임아웃: memberSn={}", user.userId());
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        } catch (DataIntegrityViolationException e) {
            // 저장 트랜잭션 롤백 후 두 유일 키의 충돌 여부를 확인한다.
            if (persistence.hasConflict(user.userId(), kakaoUserId)) {
                throw new BusinessException(UserErrorCode.KAKAO_ALREADY_LINKED);
            }
            throw e;
        } finally {
            releaseLifecycleLockSafely(user.userId(), lockToken);
        }
        return new KakaoLinkResponse(true);
    }

    private void validateCurrentSessionOrThrow(long memberSn, String currentSid) {
        final Optional<SessionSnapshot> session;
        try {
            session = memberSessionRepository.findSession(memberSn);
        } catch (DataAccessException e) {
            log.error("카카오 연동 세션 조회 중 Valkey 오류: memberSn={}", memberSn, e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (session.isEmpty() || !currentSid.equals(session.get().sid())) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
    }

    private void acquireLifecycleLockOrThrow(long memberSn, String lockToken) {
        final boolean acquired;
        try {
            acquired = memberSessionRepository.acquireMemberLifecycleLock(
                memberSn, lockToken, MEMBER_LIFECYCLE_LOCK_TTL
            );
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!acquired) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
    }

    private void ensureLifecycleLockHeldOrThrow(long memberSn, String lockToken) {
        final boolean held;
        try {
            held = memberSessionRepository.isMemberLifecycleLockHeldBy(memberSn, lockToken);
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!held) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
    }

    private void releaseLifecycleLockSafely(long memberSn, String lockToken) {
        try {
            memberSessionRepository.releaseMemberLifecycleLock(memberSn, lockToken);
        } catch (DataAccessException e) {
            log.warn("카카오 연동 회원 생애주기 락 해제 중 Valkey 오류 발생: memberSn={}", memberSn, e);
        }
    }
}
