package com.br.user.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 포트원 V2 본인인증 API 연동 설정.
 * 비밀값({@code apiSecret})은 환경 변수({@code PORTONE_API_SECRET})로만 주입하며 로그·저장소에 남기지 않는다.
 */
@ConfigurationProperties(prefix = "portone")
public record PortOneProperties(
    String baseUrl,
    String apiSecret,
    String storeId,
    Duration connectTimeout,
    Duration readTimeout
) {

    public static final String DEFAULT_BASE_URL = "https://api.portone.io";
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(3);
    public static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(10);

    public PortOneProperties {
        baseUrl = (baseUrl == null || baseUrl.isBlank()) ? DEFAULT_BASE_URL : baseUrl.strip();
        apiSecret = apiSecret == null ? "" : apiSecret.strip();
        storeId = (storeId == null || storeId.isBlank()) ? null : storeId.strip();
        connectTimeout = connectTimeout == null ? DEFAULT_CONNECT_TIMEOUT : connectTimeout;
        readTimeout = readTimeout == null ? DEFAULT_READ_TIMEOUT : readTimeout;
    }

    @Override
    public String toString() {
        return "PortOneProperties[baseUrl=" + baseUrl
            + ", apiSecret=[REDACTED]"
            + ", storeId=" + storeId
            + ", connectTimeout=" + connectTimeout
            + ", readTimeout=" + readTimeout + "]";
    }
}
