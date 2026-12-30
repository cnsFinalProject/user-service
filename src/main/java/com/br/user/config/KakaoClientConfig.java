package com.br.user.config;

import java.net.URI;
import java.net.http.HttpClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@Profile("!local & !test")
@EnableConfigurationProperties(KakaoProperties.class)
public class KakaoClientConfig {

    @Bean
    public RestClient kapiRestClient(KakaoProperties properties) {
        if (properties.appId() == null || properties.appId() <= 0) {
            throw new IllegalStateException("카카오 앱 ID(KAKAO_APP_ID)가 필요합니다.");
        }
        final URI uri;
        try {
            uri = URI.create(properties.apiBaseUrl());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("카카오 서버 주소 형식이 올바르지 않습니다.");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
            || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalStateException("카카오 서버 주소는 HTTPS 기본 주소여야 합니다.");
        }

        HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(properties.connectTimeout())
            .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(properties.readTimeout());
        return RestClient.builder().baseUrl(properties.apiBaseUrl()).requestFactory(factory).build();
    }
}
