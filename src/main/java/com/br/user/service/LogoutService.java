package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.event.UserLoggedOutEventPublisher;
import com.br.user.repository.MemberSessionRepository;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * API-USR-13 현재 세션 로그아웃.
 *
 * <p>ONBOARDING 세션의 로그아웃이 가입 완료(API-USR-08)의 DB 커밋과 세션 승격 사이에 끼어들지 않도록
 * 동일한 회원 생애주기 분산 락({@code member:lifecycle:lock:{memberSn}})으로 직렬화한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LogoutService {

    /** 동일 회원 생애주기 직렬화 락 TTL (API-USR-05 · 08 · 11과 공유) */
    private static final Duration MEMBER_LIFECYCLE_LOCK_TTL = Duration.ofSeconds(15);

    private final MemberSessionRepository memberSessionRepository;
    private final UserLoggedOutEventPublisher eventPublisher;
    private final Clock clock;

    public void logout(long memberSn, String sessionId, String rawDeviceId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }

        String lockToken = UUID.randomUUID().toString();
        final boolean lockAcquired;
        try {
            lockAcquired = memberSessionRepository.acquireMemberLifecycleLock(
                memberSn, lockToken, MEMBER_LIFECYCLE_LOCK_TTL
            );
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!lockAcquired) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }

        final boolean deleted;
        try {
            deleted = memberSessionRepository.deleteSessionIfSidMatches(memberSn, sessionId);
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        } finally {
            releaseMemberLifecycleLockSafely(memberSn, lockToken);
        }

        if (deleted) {
            try {
                eventPublisher.publishUserLoggedOut(
                    memberSn, sessionId, MemberSessionRepository.normalizeDeviceId(rawDeviceId), clock.instant()
                );
            } catch (RuntimeException e) {
                log.warn("로그아웃 이벤트 발행에 실패했습니다. 회원 일련번호={}, 예외 유형={}", memberSn, e.getClass().getSimpleName());
            }
        }
    }

    private void releaseMemberLifecycleLockSafely(long memberSn, String lockToken) {
        try {
            memberSessionRepository.releaseMemberLifecycleLock(memberSn, lockToken);
        } catch (DataAccessException e) {
            log.warn("회원 생애주기 락 해제 중 Valkey 오류 발생 (TTL 만료로 자동 해제 예정): memberSn={}", memberSn, e);
        }
    }
}
