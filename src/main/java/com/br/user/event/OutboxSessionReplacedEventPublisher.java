package com.br.user.event;

import com.br.common.event.EventPublisher;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class OutboxSessionReplacedEventPublisher implements SessionReplacedEventPublisher {

    private final EventPublisher eventPublisher;

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void publishSessionReplaced(
        Long memberSn,
        String previousSessionId,
        String newSessionId,
        String previousDeviceId,
        String newDeviceId,
        Instant occurredAt
    ) {
        if (memberSn == null || previousSessionId == null || previousSessionId.isBlank()) {
            throw new IllegalArgumentException("회원 일련번호와 세션 ID가 필요합니다.");
        }
        SessionReplacedEvent event = new SessionReplacedEvent(
            memberSn, UserEvents.deviceIdOrNull(previousDeviceId), previousSessionId, UserEvents.deviceIdOrNull(newDeviceId)
        );
        eventPublisher.publish(UserEvents.SESSION_REPLACED, String.valueOf(memberSn), event);
    }
}
