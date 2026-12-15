package com.br.user;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** 테스트용 MariaDB와 Kafka. Docker가 켜져 있어야 한다. */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    MariaDBContainer mariaDbContainer() {
        return new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafkaContainer() {
        // 앱의 kafka-clients(4.2)와 같은 버전. 3.9.0 이미지는 컨트롤러 주소를 0.0.0.0으로 잡아 뜨지 않는다.
        return new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"));
    }
}
