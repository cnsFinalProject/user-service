package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.event.UserLoggedOutEventPublisher;
import com.br.user.repository.MemberSessionRepository;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/** API-USR-13 현재 세션 로그아웃. */
@Slf4j
@Service
@RequiredArgsConstructor
public class LogoutService {

    private final MemberSessionRepository memberSessionRepository;
    private final UserLoggedOutEventPublisher eventPublisher;
    private final Clock clock;

    public void logout(long memberSn, String sessionId, String rawDeviceId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        boolean deleted;
        try {
            deleted = memberSessionRepository.deleteSessionIfSidMatches(memberSn, sessionId);
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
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
}
