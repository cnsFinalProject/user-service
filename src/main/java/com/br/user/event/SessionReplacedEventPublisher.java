package com.br.user.event;

import java.time.Instant;

/**
 * 다른 기기 로그인으로 기존 세션이 교체되었을 때(EVT-12 session-replaced) 알림 발행을 추상화하는 경계.
 *
 * <p>user-service는 전달 채널(WebSocket, FCM, 카카오 알림톡 등)을 알지 못하며,
 * WBS 3.2.7 Outbox 도입 시 {@code tb_otbx_evt_t} 저장 구현체로 교체한다.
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
