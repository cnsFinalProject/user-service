package com.br.common.client;

import feign.RequestInterceptor;
import feign.codec.ErrorDecoder;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * 서비스끼리 부르는 /internal/** 호출(OpenFeign)의 공통 설정. 모든 @FeignClient에 같이 걸린다.
 * 시간 제한은 application.yml의 spring.cloud.openfeign.client.config에서 정한다.
 * 실패한 호출을 다시 보내지 않는다(Spring Cloud OpenFeign 기본값). PIN 승인 토큰처럼 한 번만 써야 하는 호출이 있어서다.
 */
@Configuration(proxyBeanMethods = false)
@EnableFeignClients(basePackages = "com.br")
public class FeignCommonConfig {

    @Bean
    RequestInterceptor gatewayHeaderRelay() {
        return new GatewayHeaderRelay();
    }

    @Bean
    ErrorDecoder internalApiErrorDecoder(JsonMapper jsonMapper) {
        return new InternalApiErrorDecoder(jsonMapper);
    }
}
