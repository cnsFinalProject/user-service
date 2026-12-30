package com.br.user.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "kakao")
public record KakaoProperties(
    String apiBaseUrl,
    Long appId,
    Duration connectTimeout,
    Duration readTimeout
) {
    public KakaoProperties {
        apiBaseUrl = apiBaseUrl == null || apiBaseUrl.isBlank() ? "https://kapi.kakao.com" : apiBaseUrl.strip();
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(2) : connectTimeout;
        readTimeout = readTimeout == null ? Duration.ofSeconds(5) : readTimeout;
    }

    @Override
    public String toString() {
        return "KakaoProperties[인증 정보 비공개]";
    }
}
