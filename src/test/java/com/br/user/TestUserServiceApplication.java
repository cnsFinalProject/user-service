package com.br.user;

import org.springframework.boot.SpringApplication;

/** 로컬에서 MariaDB와 Kafka를 컨테이너로 띄워 앱을 실행한다. Docker가 켜져 있어야 한다. */
public class TestUserServiceApplication {

    public static void main(String[] args) {
        SpringApplication.from(UserServiceApplication::main).with(TestcontainersConfiguration.class).run(args);
    }
}
