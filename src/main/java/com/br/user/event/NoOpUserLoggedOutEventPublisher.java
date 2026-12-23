package com.br.user.event;

import java.time.Instant;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** 아웃박스 연동 전 로그아웃 이벤트 발생 사실을 기록한다. */
@Slf4j
@Component
public class NoOpUserLoggedOutEventPublisher implements UserLoggedOutEventPublisher {

    @Override
    public void publishUserLoggedOut(Long memberSn, String sessionId, String deviceId, Instant occurredAt) {
        log.info("EVT-11 user-logged-out 발행 예정(아웃박스 연동 전). 회원 일련번호={}, 발생 시각={}", memberSn, occurredAt);
    }
}
