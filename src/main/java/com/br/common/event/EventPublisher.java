package com.br.common.event;

import com.br.common.web.TraceIdFilter;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * 이벤트를 보낸다. 실제로는 outbox_event 표에 한 줄을 쓰고, Kafka로 내보내는 일은 OutboxRelay가 한다.
 * 상태 변경과 같은 트랜잭션 안에서만 부를 수 있다. 트랜잭션 밖에서 부르면 예외가 난다.
 *
 * <pre>
 * &#64;Transactional
 * public void startDisburse(...) {
 *     ConditionalUpdate.require(contractRepository.changeStatus(id, CONCLUDED, DISBURSING), ...);
 *     eventPublisher.publish("disburse-requested", String.valueOf(contractId), new DisburseRequested(...));
 * }
 * </pre>
 */
@Component
public class EventPublisher {

    private final OutboxEventRepository repository;
    private final JsonMapper jsonMapper;

    public EventPublisher(OutboxEventRepository repository, JsonMapper jsonMapper) {
        this.repository = repository;
        this.jsonMapper = jsonMapper;
    }

    /**
     * @param eventType  API 명세 이벤트 이름(= Kafka 토픽). 예: disburse-requested
     * @param messageKey Kafka 키. 같은 키는 보낸 순서대로 받는다. 계약 이벤트는 contractId
     * @param payload    API 명세 이벤트 탭의 내용 칸을 담은 record
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void publish(String eventType, String messageKey, Object payload) {
        String json = jsonMapper.writeValueAsString(payload);
        repository.save(new OutboxEvent(eventType, messageKey, json, TraceIdFilter.current()));
    }
}
