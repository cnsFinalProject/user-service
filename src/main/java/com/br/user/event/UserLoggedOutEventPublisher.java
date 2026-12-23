package com.br.user.event;

import java.time.Instant;

/** EVT-11 로그아웃 이벤트 발행 경계. */
public interface UserLoggedOutEventPublisher {

    void publishUserLoggedOut(Long memberSn, String sessionId, String deviceId, Instant occurredAt);
}
