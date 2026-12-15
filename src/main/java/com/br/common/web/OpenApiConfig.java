package com.br.common.web;

import com.br.common.auth.AuthUser;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Swagger(springdoc) 공통 설정. 문서는 /swagger-ui.html, JSON은 /v3/api-docs.
 * gateway는 이 주소를 밖으로 열지 않는다. 각 API 설명 첫 줄에는 API ID와 기능 ID를 적는다.
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    static {
        // @CurrentUser AuthUser는 gateway 헤더에서 채우는 값이라 문서의 입력 칸에서 뺀다.
        SpringDocUtils.getConfig().addRequestWrapperToIgnore(AuthUser.class);
    }

    @Bean
    OpenAPI openApi(@Value("${spring.application.name}") String applicationName) {
        return new OpenAPI().info(new Info().title(applicationName).version("v1"));
    }
}
