package com.br.user.config;

import java.net.http.HttpClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 포트원 V2 외부 API 호출용 {@link RestClient} 설정.
 * {@code local}/{@code test} 프로필에서는 {@code MockIdentityVerificationClient}를 사용하므로 빈을 생성하지 않는다.
 */
@Configuration
@Profile("!local & !test")
@EnableConfigurationProperties(PortOneProperties.class)
public class PortOneClientConfig {

    public static final String PORTONE_REST_CLIENT_BEAN = "portOneRestClient";

    @Bean(PORTONE_REST_CLIENT_BEAN)
    public RestClient portOneRestClient(PortOneProperties properties) {
        if (properties.apiSecret().isBlank()) {
            throw new IllegalStateException(
                "PORTONE_API_SECRET이 설정되지 않았습니다. local/test 외 환경에서는 포트원 V2 API Secret이 필수입니다."
            );
        }

        HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(properties.connectTimeout())
            .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());

        return RestClient.builder()
            .baseUrl(properties.baseUrl())
            .requestFactory(requestFactory)
            .defaultHeader(HttpHeaders.AUTHORIZATION, "PortOne " + properties.apiSecret())
            .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
            .build();
    }
}
