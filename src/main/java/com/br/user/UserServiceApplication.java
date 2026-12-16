package com.br.user;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.SpringBootApplication;

// common 라이브러리(com.br.common)의 빈·JPA 엔티티까지 읽도록 com.br 전체를 스캔
@SpringBootApplication(scanBasePackages = "com.br")
@AutoConfigurationPackage(basePackages = "com.br")
public class UserServiceApplication {

	public static void main(String[] args) {
		SpringApplication.run(UserServiceApplication.class, args);
	}

}
