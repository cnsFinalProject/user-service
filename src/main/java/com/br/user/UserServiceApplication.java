package com.br.user;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 서비스 패키지(com.br.user)와 공통 패키지(com.br.common)를 같이 읽도록 com.br부터 찾는다.
 * AutoConfigurationPackage는 JPA 엔티티와 리포지토리도 com.br 아래에서 찾게 한다.
 */
@SpringBootApplication(scanBasePackages = "com.br")
@AutoConfigurationPackage(basePackages = "com.br")
public class UserServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(UserServiceApplication.class, args);
    }
}
