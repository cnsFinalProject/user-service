package com.br.user.event;

import java.time.Instant;

/**
 * PIN 잠금(EVT-14) 이벤트는 잠금을 기록하는 DB 트랜잭션 안에서 발행한다.
 */
public interface PinLockedEventPublisher {

    void publishPinLocked(Long memberSn, Instant lockedAt);
}
