package com.br.user.event;

import java.time.Instant;

/**
 * 다른 기기 로그인으로 기존 세션이 교체되었을 때(EVT-12 session-replaced) 알림 발행을 추상화하는 경계.
 */
public interface SessionReplacedEventPublisher {

    void publishSessionReplaced(
        Long memberSn,
        String previousSessionId,
        String newSessionId,
        String previousDeviceId,
        String newDeviceId,
        Instant occurredAt
    );
}
