package com.br.common.event;

import java.nio.charset.StandardCharsets;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 받은 이벤트를 두 번 처리하지 않게 한다. 리스너의 업무 처리와 같은 트랜잭션에서 부른다.
 *
 * <pre>
 * &#64;KafkaListener(topics = "transfer-result")
 * &#64;Transactional
 * public void on(ConsumerRecord&lt;String, String&gt; record) {
 *     if (!processedEvents.firstTime(record)) {
 *         return;
 *     }
 *     TransferResult event = jsonMapper.readValue(record.value(), TransferResult.class);
 *     ...
 * }
 * </pre>
 * 업무 처리가 실패해 롤백되면 processed_event 줄도 같이 사라져서 다시 받았을 때 다시 처리한다.
 */
@Component
public class ProcessedEvents {

    private final ProcessedEventRepository repository;

    public ProcessedEvents(ProcessedEventRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean firstTime(ConsumerRecord<?, ?> record) {
        return repository.insertIfAbsent(eventIdOf(record), record.topic()) == 1;
    }

    public static String eventIdOf(ConsumerRecord<?, ?> record) {
        Header header = record.headers().lastHeader(EventHeaders.EVENT_ID);
        if (header == null) {
            throw new IllegalArgumentException("eventId 헤더가 없는 이벤트: " + record.topic());
        }
        return new String(header.value(), StandardCharsets.UTF_8);
    }
}
