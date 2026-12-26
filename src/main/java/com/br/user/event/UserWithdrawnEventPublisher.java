package com.br.user.event;

import java.time.Instant;

/**
 * 회원 탈퇴(EVT-13 user-withdrawn) 이벤트 발행 경계 인터페이스.
 *
 * <p>Outbox 원자 커밋 규칙을 준수하기 위해 반드시 회원 탈퇴 DB 트랜잭션 내부에서 호출한다.
 * WBS 3.2.7에서 {@code EventPublisher} 기반 Outbox 구현체로 교체한다.
 */
public interface UserWithdrawnEventPublisher {

    void publishUserWithdrawn(Long memberSn, Instant withdrawnAt);
}
