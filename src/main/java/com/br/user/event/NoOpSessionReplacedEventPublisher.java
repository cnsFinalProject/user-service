package com.br.user.event;

import java.time.Instant;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * WBS 3.2.7 Outbox 도입 전 기본 세션 교체 이벤트 발행기.
 * 민감정보(토큰·비밀번호) 없이 이벤트 발생 사실만 구조화 로그로 남긴다.
 */
@Slf4j
@Component
public class NoOpSessionReplacedEventPublisher implements SessionReplacedEventPublisher {

    @Override
    public void publishSessionReplaced(
        Long memberSn,
        String previousSessionId,
        String newSessionId,
        String previousDeviceId,
        String newDeviceId,
        Instant occurredAt
    ) {
        log.info(
            "EVT-12 session-replaced 발행 예정(Outbox 연동 전): memberSn={}, occurredAt={}",
            memberSn,
            occurredAt
        );
    }
}
