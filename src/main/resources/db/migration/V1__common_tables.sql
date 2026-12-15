-- 모든 서비스가 같이 갖는 표. 서비스 자기 표는 V2부터 쓴다.

-- 보낼 이벤트. 상태 변경과 같은 트랜잭션에 쓰고, OutboxRelay가 Kafka로 내보낸다.
CREATE TABLE outbox_event (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    event_id     CHAR(36)     NOT NULL,
    event_type   VARCHAR(100) NOT NULL COMMENT 'Kafka 토픽 이름과 같다. 예: disburse-requested',
    message_key  VARCHAR(64)  NOT NULL COMMENT 'Kafka 키. 계약 이벤트는 contractId, 세션 이벤트는 userId',
    payload      LONGTEXT     NOT NULL COMMENT 'API 명세 이벤트 탭의 내용 칸 JSON',
    trace_id     VARCHAR(64)  NULL,
    status       VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / PUBLISHED',
    attempts     INT          NOT NULL DEFAULT 0,
    last_error   VARCHAR(500) NULL,
    created_at   DATETIME(6)  NOT NULL,
    published_at DATETIME(6)  NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_outbox_event_event_id (event_id),
    KEY idx_outbox_event_status_id (status, id)
);

-- 받은 이벤트. 같은 이벤트를 두 번 처리하지 않게 한다.
CREATE TABLE processed_event (
    event_id     CHAR(36)     NOT NULL,
    event_type   VARCHAR(100) NOT NULL,
    processed_at DATETIME(6)  NOT NULL,
    PRIMARY KEY (event_id)
);

-- 여러 Pod 중 하나만 정해진 시각의 일을 하게 하는 잠금 (ShedLock)
CREATE TABLE shedlock (
    name       VARCHAR(64)  NOT NULL,
    lock_until TIMESTAMP(3) NOT NULL,
    locked_at  TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    locked_by  VARCHAR(255) NOT NULL,
    PRIMARY KEY (name)
);
