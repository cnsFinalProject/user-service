package com.br.common.event;

/** Kafka 메시지 헤더 이름. 본문은 명세의 내용 칸 그대로 두고, 공통 값은 헤더로 싣는다. */
public final class EventHeaders {

    public static final String EVENT_ID = "eventId";
    public static final String TRACE_ID = "traceId";

    private EventHeaders() {
    }
}
