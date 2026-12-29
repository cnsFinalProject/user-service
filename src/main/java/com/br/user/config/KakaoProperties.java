package com.br.user.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "kakao")
public record KakaoProperties(
    String authBaseUrl,
    String apiBaseUrl,
    String restApiKey,
    String clientSecret,
    Duration connectTimeout,
    Duration readTimeout,
    List<String> allowedRedirectUris
) {
    public KakaoProperties {
        authBaseUrl = authBaseUrl == null || authBaseUrl.isBlank() ? "https://kauth.kakao.com" : authBaseUrl;
        apiBaseUrl = apiBaseUrl == null || apiBaseUrl.isBlank() ? "https://kapi.kakao.com" : apiBaseUrl;
        restApiKey = restApiKey == null ? "" : restApiKey.strip();
        clientSecret = clientSecret == null ? "" : clientSecret.strip();
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(2) : connectTimeout;
        readTimeout = readTimeout == null ? Duration.ofSeconds(5) : readTimeout;
        allowedRedirectUris = allowedRedirectUris == null
            ? List.of()
            : allowedRedirectUris.stream()
                .filter(uri -> uri != null && !uri.isBlank())
                .map(String::strip)
                .distinct()
                .toList();
    }

    public boolean isAllowedRedirectUri(String redirectUri) {
        return redirectUri != null && allowedRedirectUris.contains(redirectUri);
    }

    @Override
    public String toString() {
        return "KakaoProperties[인증 정보 비공개]";
    }
}
