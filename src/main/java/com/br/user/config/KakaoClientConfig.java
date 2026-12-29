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
    public RestClient kauthRestClient(KakaoProperties properties) {
        return buildClient(properties.authBaseUrl(), properties);
    }

    @Bean
    public RestClient kapiRestClient(KakaoProperties properties) {
        return buildClient(properties.apiBaseUrl(), properties);
    }

    private static RestClient buildClient(String baseUrl, KakaoProperties properties) {
        if (properties.restApiKey().isBlank()) {
            throw new IllegalStateException("카카오 REST API 키가 필요합니다.");
        }
        if (properties.allowedRedirectUris().isEmpty()) {
            throw new IllegalStateException("카카오 허용 리다이렉트 주소(KAKAO_ALLOWED_REDIRECT_URIS)가 필요합니다.");
        }
        final URI uri;
        try {
            uri = URI.create(baseUrl);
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
        return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }
}
