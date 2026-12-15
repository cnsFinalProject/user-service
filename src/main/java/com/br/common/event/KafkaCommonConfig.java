package com.br.common.event;

import com.br.common.web.TraceIdFilter;
import java.nio.charset.StandardCharsets;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.util.backoff.FixedBackOff;

/**
 * 받는 쪽 공통 설정. Spring Boot가 이 빈들을 @KafkaListener 컨테이너에 자동으로 붙인다.
 */
@Configuration(proxyBeanMethods = false)
public class KafkaCommonConfig {

    /** 1초 간격으로 3번 다시 해도 실패하면 "<토픽>.DLT"로 보낸다. 알람은 DLT를 보고 건다. */
    @Bean
    CommonErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafkaTemplate) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaTemplate,
                (record, e) -> new TopicPartition(record.topic() + ".DLT", -1));
        return new DefaultErrorHandler(recoverer, new FixedBackOff(1000L, 3L));
    }

    /** 이벤트 헤더의 traceId를 MDC에 넣어 리스너 로그에도 보낸 요청의 traceId가 찍히게 한다. */
    @Bean
    RecordInterceptor<Object, Object> traceIdRecordInterceptor() {
        return new RecordInterceptor<>() {
            @Override
            public ConsumerRecord<Object, Object> intercept(ConsumerRecord<Object, Object> record,
                                                            Consumer<Object, Object> consumer) {
                Header header = record.headers().lastHeader(EventHeaders.TRACE_ID);
                if (header != null) {
                    MDC.put(TraceIdFilter.MDC_KEY, new String(header.value(), StandardCharsets.UTF_8));
                }
                return record;
            }

            @Override
            public void afterRecord(ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
                MDC.remove(TraceIdFilter.MDC_KEY);
            }
        };
    }
}
