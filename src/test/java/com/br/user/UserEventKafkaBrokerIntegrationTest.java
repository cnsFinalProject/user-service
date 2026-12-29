package com.br.user;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.common.event.EventHeaders;
import com.br.common.event.OutboxEvent;
import com.br.common.event.OutboxEventRepository;
import com.br.common.event.OutboxRelay;
import com.br.user.event.PinLockedEventPublisher;
import com.br.user.event.SessionReplacedEventPublisher;
import com.br.user.event.UserEvents;
import com.br.user.event.UserLoggedOutEventPublisher;
import com.br.user.event.UserWithdrawnEventPublisher;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Testcontainers
@DisplayName("WBS 3.2.7 실제 Kafka 브로커·MariaDB 기반 EVT-11~14 직렬화·전송·소비 통합 검증")
class UserEventKafkaBrokerIntegrationTest {

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer(
        DockerImageName.parse("apache/kafka-native:3.8.0")
    );

    @DynamicPropertySource
    static void registerKafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    // 최초 자동 스케줄 실행이 수동 publishPending()과 겹치지 않도록 차단한다.
    @MockitoBean
    private TaskScheduler taskScheduler;

    @Autowired
    private UserLoggedOutEventPublisher userLoggedOutEventPublisher;

    @Autowired
    private SessionReplacedEventPublisher sessionReplacedEventPublisher;

    @Autowired
    private UserWithdrawnEventPublisher userWithdrawnEventPublisher;

    @Autowired
    private PinLockedEventPublisher pinLockedEventPublisher;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OutboxRelay outboxRelay;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JsonMapper jsonMapper;

    @BeforeEach
    void setUp() {
        outboxEventRepository.deleteAll();
    }

    @Test
    void 실제_Kafka_브로커로_EVT_11부터_14까지_전송_소비되고_Outbox가_PUBLISHED로_전이된다() throws Exception {
        long userId = 9001L;
        String traceId = "trace-kafka-broker-e2e-001";
        Instant now = Instant.now();

        MDC.put("traceId", traceId);
        try {
            userLoggedOutEventPublisher.publishUserLoggedOut(userId, "sid-kafka-1", "dev-kafka-1", now);
            sessionReplacedEventPublisher.publishSessionReplaced(
                userId, "sid-old-1", "sid-new-1", "dev-old-1", "dev-new-1", now
            );
            transactionTemplate.executeWithoutResult(status ->
                pinLockedEventPublisher.publishPinLocked(userId, now)
            );
            transactionTemplate.executeWithoutResult(status ->
                userWithdrawnEventPublisher.publishUserWithdrawn(userId, now)
            );
        } finally {
            MDC.remove("traceId");
        }

        List<OutboxEvent> saved = outboxEventRepository.findAll();
        assertThat(saved).hasSize(4);

        Map<String, OutboxEvent> savedByType = new HashMap<>();
        for (OutboxEvent event : saved) {
            savedByType.put(event.getEventType(), event);
        }

        int sent = outboxRelay.publishPending();
        assertThat(sent).isEqualTo(4);

        // 1) MariaDB Outbox 상태 전이 검증
        for (OutboxEvent event : saved) {
            String status = jdbcTemplate.queryForObject(
                "SELECT stts_cd FROM tb_otbx_evt_t WHERE sn = ?", String.class, event.getId()
            );
            Object publishedAt = jdbcTemplate.queryForObject(
                "SELECT pstg_dt FROM tb_otbx_evt_t WHERE sn = ?", Object.class, event.getId()
            );
            assertThat(status).isEqualTo("PUBLISHED");
            assertThat(publishedAt).isNotNull();
        }

        // 2) 실제 Kafka 브로커에서 4개 토픽 소비 후 키·헤더·JSON 본문 검증
        Map<String, ConsumerRecord<String, String>> consumed = consumeRecords(
            List.of(UserEvents.USER_LOGGED_OUT, UserEvents.SESSION_REPLACED, UserEvents.USER_WITHDRAWN, UserEvents.PIN_LOCKED),
            4,
            Duration.ofSeconds(15)
        );
        assertThat(consumed).containsOnlyKeys(
            UserEvents.USER_LOGGED_OUT,
            UserEvents.SESSION_REPLACED,
            UserEvents.USER_WITHDRAWN,
            UserEvents.PIN_LOCKED
        );

        // EVT-11 user-logged-out
        ConsumerRecord<String, String> loggedOut = consumed.get(UserEvents.USER_LOGGED_OUT);
        assertThat(loggedOut.key()).isEqualTo(String.valueOf(userId));
        assertThat(headerValue(loggedOut, EventHeaders.EVENT_ID))
            .isEqualTo(savedByType.get(UserEvents.USER_LOGGED_OUT).getEventId());
        assertThat(headerValue(loggedOut, EventHeaders.TRACE_ID)).isEqualTo(traceId);
        JsonNode loggedOutJson = jsonMapper.readTree(loggedOut.value());
        assertThat(loggedOutJson.size()).isEqualTo(3);
        assertThat(loggedOutJson.get("userId").asLong()).isEqualTo(userId);
        assertThat(loggedOutJson.get("deviceId").asString()).isEqualTo("dev-kafka-1");
        assertThat(loggedOutJson.get("sessionId").asString()).isEqualTo("sid-kafka-1");

        // EVT-12 session-replaced
        ConsumerRecord<String, String> replaced = consumed.get(UserEvents.SESSION_REPLACED);
        assertThat(replaced.key()).isEqualTo(String.valueOf(userId));
        assertThat(headerValue(replaced, EventHeaders.EVENT_ID))
            .isEqualTo(savedByType.get(UserEvents.SESSION_REPLACED).getEventId());
        assertThat(headerValue(replaced, EventHeaders.TRACE_ID)).isEqualTo(traceId);
        JsonNode replacedJson = jsonMapper.readTree(replaced.value());
        assertThat(replacedJson.size()).isEqualTo(4);
        assertThat(replacedJson.get("userId").asLong()).isEqualTo(userId);
        assertThat(replacedJson.get("oldDeviceId").asString()).isEqualTo("dev-old-1");
        assertThat(replacedJson.get("oldSessionId").asString()).isEqualTo("sid-old-1");
        assertThat(replacedJson.get("newDeviceId").asString()).isEqualTo("dev-new-1");
        assertThat(replacedJson.has("newSessionId")).isFalse();

        // EVT-13 user-withdrawn
        ConsumerRecord<String, String> withdrawn = consumed.get(UserEvents.USER_WITHDRAWN);
        assertThat(withdrawn.key()).isEqualTo(String.valueOf(userId));
        assertThat(headerValue(withdrawn, EventHeaders.EVENT_ID))
            .isEqualTo(savedByType.get(UserEvents.USER_WITHDRAWN).getEventId());
        assertThat(headerValue(withdrawn, EventHeaders.TRACE_ID)).isEqualTo(traceId);
        JsonNode withdrawnJson = jsonMapper.readTree(withdrawn.value());
        assertThat(withdrawnJson.size()).isEqualTo(1);
        assertThat(withdrawnJson.get("userId").asLong()).isEqualTo(userId);

        // EVT-14 pin-locked
        ConsumerRecord<String, String> locked = consumed.get(UserEvents.PIN_LOCKED);
        assertThat(locked.key()).isEqualTo(String.valueOf(userId));
        assertThat(headerValue(locked, EventHeaders.EVENT_ID)).isNotBlank()
            .isEqualTo(savedByType.get(UserEvents.PIN_LOCKED).getEventId());
        assertThat(headerValue(locked, EventHeaders.TRACE_ID)).isEqualTo(traceId);
        assertThat(jsonMapper.readTree(locked.value()))
            .isEqualTo(jsonMapper.readTree("{\"userId\":" + userId + "}"));
    }

    private Map<String, ConsumerRecord<String, String>> consumeRecords(
        List<String> topics,
        int expectedCount,
        Duration timeout
    ) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "user-service-it-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());

        Map<String, ConsumerRecord<String, String>> result = new HashMap<>();
        Instant deadline = Instant.now().plus(timeout);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(topics);
            while (result.size() < expectedCount && Instant.now().isBefore(deadline)) {
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
                for (ConsumerRecord<String, String> record : records) {
                    ConsumerRecord<String, String> previous = result.putIfAbsent(record.topic(), record);
                    assertThat(previous).as("토픽 %s 중복 수신 없음", record.topic()).isNull();
                }
            }
        }
        return result;
    }

    private String headerValue(ConsumerRecord<String, String> record, String key) {
        Header header = record.headers().lastHeader(key);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }
}
