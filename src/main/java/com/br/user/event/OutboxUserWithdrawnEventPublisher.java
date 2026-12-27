package com.br.user.event;

import com.br.common.event.EventPublisher;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class OutboxUserWithdrawnEventPublisher implements UserWithdrawnEventPublisher {

    private final EventPublisher eventPublisher;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void publishUserWithdrawn(Long memberSn, Instant withdrawnAt) {
        if (memberSn == null) {
            throw new IllegalArgumentException("회원 일련번호가 필요합니다.");
        }
        eventPublisher.publish(UserEvents.USER_WITHDRAWN, String.valueOf(memberSn),
            new UserWithdrawnEvent(memberSn));
    }
}
