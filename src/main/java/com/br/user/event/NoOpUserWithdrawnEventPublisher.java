package com.br.user.event;

import java.time.Instant;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * WBS 3.2.7 Outbox 구현 전까지 사용하는 기본 No-Op 회원 탈퇴 이벤트 발행기.
 */
@Slf4j
@Component
public class NoOpUserWithdrawnEventPublisher implements UserWithdrawnEventPublisher {

    @Override
    public void publishUserWithdrawn(Long memberSn, Instant withdrawnAt) {
        log.debug("회원 탈퇴 이벤트(EVT-13 user-withdrawn) No-Op 경계 호출: memberSn={}, withdrawnAt={}",
            memberSn, withdrawnAt);
    }
}
