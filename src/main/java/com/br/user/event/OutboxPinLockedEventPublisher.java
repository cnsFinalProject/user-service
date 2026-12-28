package com.br.user.event;

import com.br.common.event.EventPublisher;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class OutboxPinLockedEventPublisher implements PinLockedEventPublisher {

    private final EventPublisher eventPublisher;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void publishPinLocked(Long memberSn, Instant lockedAt) {
        if (memberSn == null) {
            throw new IllegalArgumentException("회원 일련번호가 필요합니다.");
        }
        eventPublisher.publish(UserEvents.PIN_LOCKED, String.valueOf(memberSn), new PinLockedEvent(memberSn));
    }
}
