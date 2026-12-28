package com.br.user.event;

import com.br.common.event.EventPublisher;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class OutboxUserLoggedOutEventPublisher implements UserLoggedOutEventPublisher {

    private final EventPublisher eventPublisher;

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void publishUserLoggedOut(Long memberSn, String sessionId, String deviceId, Instant occurredAt) {
        if (memberSn == null || sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("회원 일련번호와 세션 ID가 필요합니다.");
        }
        eventPublisher.publish(UserEvents.USER_LOGGED_OUT, String.valueOf(memberSn),
            new UserLoggedOutEvent(memberSn, UserEvents.deviceIdOrNull(deviceId), sessionId));
    }
}
