package com.br.user.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class PortOneClientConfigTest {

    private final PortOneClientConfig config = new PortOneClientConfig();

    @Test
    @DisplayName("PORTONE_API_SECRET이 비어 있으면 빈 생성 단계에서 즉시 예외를 던진다")
    void 시크릿_미설정시_기동_실패한다() {
        PortOneProperties properties = new PortOneProperties(
            "https://api.portone.io",
            "   ",
            null,
            Duration.ofSeconds(3),
            Duration.ofSeconds(10)
        );

        assertThatThrownBy(() -> config.portOneRestClient(properties))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("PORTONE_API_SECRET");
    }

    @Test
    @DisplayName("유효한 설정으로 포트원 전용 RestClient를 생성한다")
    void 유효한_설정으로_RestClient를_생성한다() {
        PortOneProperties properties = new PortOneProperties(
            null,
            "fake-portone-secret",
            "store-test-001",
            null,
            null
        );

        RestClient restClient = config.portOneRestClient(properties);

        assertThat(restClient).isNotNull();
        assertThat(properties.baseUrl()).isEqualTo(PortOneProperties.DEFAULT_BASE_URL);
        assertThat(properties.connectTimeout()).isEqualTo(PortOneProperties.DEFAULT_CONNECT_TIMEOUT);
        assertThat(properties.readTimeout()).isEqualTo(PortOneProperties.DEFAULT_READ_TIMEOUT);
        assertThat(properties.toString())
            .doesNotContain("fake-portone-secret")
            .contains("[REDACTED]");
    }
}
