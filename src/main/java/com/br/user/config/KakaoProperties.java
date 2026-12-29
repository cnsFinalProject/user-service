package com.br.user.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "kakao")
public record KakaoProperties(
    String authBaseUrl,
    String apiBaseUrl,
    String restApiKey,
    String clientSecret,
    Duration connectTimeout,
    Duration readTimeout
) {
    public KakaoProperties {
        authBaseUrl = authBaseUrl == null || authBaseUrl.isBlank() ? "https://kauth.kakao.com" : authBaseUrl;
        apiBaseUrl = apiBaseUrl == null || apiBaseUrl.isBlank() ? "https://kapi.kakao.com" : apiBaseUrl;
        restApiKey = restApiKey == null ? "" : restApiKey.strip();
        clientSecret = clientSecret == null ? "" : clientSecret.strip();
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(2) : connectTimeout;
        readTimeout = readTimeout == null ? Duration.ofSeconds(5) : readTimeout;
    }

    @Override
    public String toString() {
        return "KakaoProperties[인증 정보 비공개]";
    }
}
