package com.br.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.br.common.event.EventHeaders;
import com.br.common.event.EventPublisher;
import com.br.common.event.OutboxEvent;
import com.br.common.event.OutboxEventRepository;
import com.br.common.event.OutboxRelay;
import com.br.common.event.ProcessedEvents;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

@IntegrationTest
class OutboxTest {

    record SampleEvent(long contractId, int amount) {
    }

    @Autowired
    EventPublisher eventPublisher;

    @Autowired
    OutboxRelay outboxRelay;

    @Autowired
    OutboxEventRepository outboxRepository;

    @Autowired
    ProcessedEvents processedEvents;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    KafkaConnectionDetails kafka;

    @BeforeEach
    void clean() {
        outboxRepository.deleteAll();
    }

    @Test
    void 트랜잭션_밖에서_이벤트를_보내면_예외() {
        assertThatThrownBy(() -> eventPublisher.publish("sample-event", "1", new SampleEvent(1, 100)))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void 롤백되면_이벤트도_남지_않는다() {
        tx.executeWithoutResult(status -> {
            eventPublisher.publish("sample-event", "1", new SampleEvent(1, 100));
            status.setRollbackOnly();
        });
        assertThat(outboxRepository.count()).isZero();
    }

    @Test
    void 커밋된_이벤트를_Kafka로_내보내고_PUBLISHED로_바꾼다() {
        tx.executeWithoutResult(status -> {
            eventPublisher.publish("outbox-test", "7", new SampleEvent(7, 300000));
            eventPublisher.publish("outbox-test", "7", new SampleEvent(7, 100000));
        });

        assertThat(outboxRelay.publishPending()).isEqualTo(2);

        List<OutboxEvent> rows = outboxRepository.findAll();
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.getStatus()).isEqualTo(OutboxEvent.Status.PUBLISHED);
            assertThat(row.getPublishedAt()).isNotNull();
        });

        List<ConsumerRecord<String, String>> received = readAll("outbox-test", 2);
        assertThat(received).extracting(ConsumerRecord::key).containsExactly("7", "7");
        assertThat(received).extracting(ConsumerRecord::value)
                .containsExactly("{\"contractId\":7,\"amount\":300000}", "{\"contractId\":7,\"amount\":100000}");
        assertThat(new String(received.get(0).headers().lastHeader(EventHeaders.EVENT_ID).value(),
                StandardCharsets.UTF_8)).isEqualTo(rows.get(0).getEventId());

        assertThat(outboxRelay.publishPending()).isZero();
    }

    @Test
    void 같은_이벤트는_한_번만_처리한다() {
        tx.executeWithoutResult(status -> eventPublisher.publish("dedupe-test", "9", new SampleEvent(9, 1)));
        outboxRelay.publishPending();
        ConsumerRecord<String, String> record = readAll("dedupe-test", 1).get(0);

        Boolean first = tx.execute(status -> processedEvents.firstTime(record));
        Boolean second = tx.execute(status -> processedEvents.firstTime(record));

        assertThat(first).isTrue();
        assertThat(second).isFalse();
    }

    @Test
    void 처리가_롤백되면_다음에_다시_처리한다() {
        tx.executeWithoutResult(status -> eventPublisher.publish("rollback-test", "5", new SampleEvent(5, 1)));
        outboxRelay.publishPending();
        ConsumerRecord<String, String> record = readAll("rollback-test", 1).get(0);

        tx.executeWithoutResult(status -> {
            assertThat(processedEvents.firstTime(record)).isTrue();
            status.setRollbackOnly();
        });
        Boolean again = tx.execute(status -> processedEvents.firstTime(record));

        assertThat(again).isTrue();
    }

    private List<ConsumerRecord<String, String>> readAll(String topic, int expected) {
        Map<String, Object> props = Map.of(
                "bootstrap.servers", String.join(",", kafka.getBootstrapServers()),
                "group.id", "test-" + topic,
                "auto.offset.reset", "earliest");
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            List<ConsumerRecord<String, String>> all = new java.util.ArrayList<>();
            long deadline = System.currentTimeMillis() + 15_000;
            while (all.size() < expected && System.currentTimeMillis() < deadline) {
                ConsumerRecords<String, String> polled = consumer.poll(Duration.ofMillis(500));
                polled.forEach(all::add);
            }
            return all;
        }
    }
}
