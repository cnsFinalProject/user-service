package com.br.user.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.ErrorCode;
import com.br.user.config.KakaoClientConfig;
import com.br.user.config.KakaoProperties;
import com.br.user.service.UserErrorCode;
import java.net.SocketTimeoutException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

class HttpKakaoOAuthClientTest {

    private static final String TOKEN_INFO_URL = "https://kapi.kakao.com/v1/user/access_token_info";
    private static final long APP_ID = 123456L;

    private final RestClient.Builder api = RestClient.builder().baseUrl("https://kapi.kakao.com");
    private final MockRestServiceServer apiServer = MockRestServiceServer.bindTo(api).build();

    private HttpKakaoOAuthClient client() {
        var properties = new KakaoProperties(null, APP_ID, null, null);
        assertThat(properties.toString()).doesNotContain(Long.toString(APP_ID));
        return new HttpKakaoOAuthClient(api.build(), properties);
    }

    @Test
    void 액세스_토큰을_검증해_app_id가_일치하면_카카오_회원번호를_반환한다() {
        apiServer.expect(requestTo(TOKEN_INFO_URL))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer fake-access-token"))
            .andRespond(withSuccess("{\"id\":9876543210,\"expires_in\":3600,\"app_id\":123456}", MediaType.APPLICATION_JSON));

        assertThat(client().fetchKakaoUserId("fake-access-token")).isEqualTo("9876543210");
        apiServer.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"id\":9876543210,\"app_id\":999999}",
        "{\"id\":9876543210}",
        "{\"id\":9876543210,\"app_id\":null}",
        "{\"id\":9876543210,\"app_id\":\"123456\"}"
    })
    void 응답의_app_id가_설정과_다르거나_누락되면_KAKAO_AUTH_FAILED를_반환한다(String body) {
        failWith(withSuccess(body, MediaType.APPLICATION_JSON), UserErrorCode.KAKAO_AUTH_FAILED);
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "\t", "bad\ntoken", "bad\rtoken"})
    void 공백이거나_제어문자가_포함된_액세스_토큰은_외부_호출_없이_KAKAO_AUTH_FAILED를_반환한다(String badToken) {
        assertThatThrownBy(() -> client().fetchKakaoUserId(badToken))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(UserErrorCode.KAKAO_AUTH_FAILED));
        apiServer.verify();
    }

    @ParameterizedTest
    @CsvSource({
        "BAD_REQUEST, KAKAO_AUTH_FAILED",
        "UNAUTHORIZED, KAKAO_AUTH_FAILED",
        "FORBIDDEN, KAKAO_AUTH_FAILED",
        "TOO_MANY_REQUESTS, UPSTREAM_UNAVAILABLE",
        "BAD_GATEWAY, UPSTREAM_UNAVAILABLE",
        "SERVICE_UNAVAILABLE, UPSTREAM_UNAVAILABLE"
    })
    void 카카오_API_오류_상태를_변환하고_본문은_버린다(HttpStatus status, String expectedName) {
        ErrorCode expected = expectedName.equals("KAKAO_AUTH_FAILED")
            ? UserErrorCode.KAKAO_AUTH_FAILED
            : CommonErrorCode.UPSTREAM_UNAVAILABLE;
        failWith(withStatus(status).body("fake-access-token"), expected);
    }

    @Test
    void 통신_시간초과는_재시도하지_않고_503으로_변환한다() {
        failWith(withException(new SocketTimeoutException("fake-access-token")), CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"app_id\":123456}",
        "{\"app_id\":123456,\"id\":null}",
        "{\"app_id\":123456,\"id\":0}",
        "{\"app_id\":123456,\"id\":-1}",
        "{\"app_id\":123456,\"id\":1.2}",
        "{\"app_id\":123456,\"id\":\"1\"}",
        "{\"app_id\":123456,\"id\":9223372036854775808}"
    })
    void 양의_정수_회원번호가_없으면_503을_반환한다(String body) {
        failWith(withSuccess(body, MediaType.APPLICATION_JSON), CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    private void failWith(ResponseCreator response, ErrorCode expected) {
        apiServer.expect(requestTo(TOKEN_INFO_URL)).andRespond(response);
        var client = client();
        assertThatThrownBy(() -> client.fetchKakaoUserId("fake-access-token"))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(expected))
            .hasNoCause()
            .hasMessageNotContaining("fake-");
        apiServer.verify();
    }

    @Test
    void 실제_연동은_양수_KAKAO_APP_ID와_HTTPS_API_주소가_필수다() {
        var config = new KakaoClientConfig();
        var missingAppId = new KakaoProperties(null, null, null, null);
        var zeroAppId = new KakaoProperties(null, 0L, null, null);
        var negativeAppId = new KakaoProperties(null, -1L, null, null);
        var insecureHttp = new KakaoProperties("http://kapi.kakao.com", APP_ID, null, null);
        var missingHost = new KakaoProperties("https:///missing", APP_ID, null, null);
        assertThatThrownBy(() -> config.kapiRestClient(missingAppId)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> config.kapiRestClient(zeroAppId)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> config.kapiRestClient(negativeAppId)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> config.kapiRestClient(insecureHttp)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> config.kapiRestClient(missingHost)).isInstanceOf(IllegalStateException.class);
        assertThat(config.kapiRestClient(new KakaoProperties("https://kapi.kakao.com", APP_ID, null, null))).isNotNull();
    }

    @Test
    void 모의_클라이언트는_같은_토큰에_같은_번호를_부여하고_실패를_구분한다() {
        var mock = new MockKakaoOAuthClient();
        assertThat(mock.fetchKakaoUserId("mock-kakao-token"))
            .matches("[1-9][0-9]*").isEqualTo(mock.fetchKakaoUserId("mock-kakao-token"));
        assertThatThrownBy(() -> mock.fetchKakaoUserId("invalid-token"))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(UserErrorCode.KAKAO_AUTH_FAILED));
        assertThatThrownBy(() -> mock.fetchKakaoUserId("upstream-error-test"))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE));
    }

    @Test
    void 동시_호출_상한을_초과하면_외부_호출_없이_503을_반환하고_완료_후_슬롯을_회수한다() throws Exception {
        CountDownLatch inFlight = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean releasedInTime = new AtomicBoolean(false);
        RestClient.Builder blockingBuilder = RestClient.builder().baseUrl("https://kapi.kakao.com");
        MockRestServiceServer blockingServer = MockRestServiceServer.bindTo(blockingBuilder).build();
        blockingServer.expect(requestTo(TOKEN_INFO_URL))
            .andRespond(req -> {
                inFlight.countDown();
                try {
                    releasedInTime.set(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return withSuccess("{\"id\":1001,\"app_id\":123456}", MediaType.APPLICATION_JSON).createResponse(req);
            });
        blockingServer.expect(requestTo(TOKEN_INFO_URL))
            .andRespond(withSuccess("{\"id\":1002,\"app_id\":123456}", MediaType.APPLICATION_JSON));

        var limitedClient = new HttpKakaoOAuthClient(
            blockingBuilder.build(), new KakaoProperties(null, APP_ID, null, null), 1
        );

        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<String> first = executor.submit(() -> limitedClient.fetchKakaoUserId("token-1"));
            assertThat(inFlight.await(5, TimeUnit.SECONDS)).isTrue();

            // 점유 중 연속 2회 초과 요청 모두 거절되는지 확인(실패 경로의 슬롯 과다 반환 방어)
            assertThatThrownBy(() -> limitedClient.fetchKakaoUserId("token-overflow-1"))
                .isInstanceOfSatisfying(BusinessException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE));
            assertThatThrownBy(() -> limitedClient.fetchKakaoUserId("token-overflow-2"))
                .isInstanceOfSatisfying(BusinessException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE));

            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("1001");
            assertThat(releasedInTime.get()).isTrue();
        }

        // 앞선 호출 완료 후 슬롯이 반환되어 후속 호출은 정상 통과
        assertThat(limitedClient.fetchKakaoUserId("token-2")).isEqualTo("1002");
        blockingServer.verify();
    }

    @Test
    void 카카오_외부_호출_예외_발생_후에도_동시_호출_슬롯이_반환되어_후속_요청이_통과한다() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://kapi.kakao.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(TOKEN_INFO_URL))
            .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        server.expect(requestTo(TOKEN_INFO_URL))
            .andRespond(withSuccess("{\"id\":2001,\"app_id\":123456}", MediaType.APPLICATION_JSON));

        var limitedClient = new HttpKakaoOAuthClient(
            builder.build(), new KakaoProperties(null, APP_ID, null, null), 1
        );

        assertThatThrownBy(() -> limitedClient.fetchKakaoUserId("token-fail"))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE));
        assertThat(limitedClient.fetchKakaoUserId("token-ok")).isEqualTo("2001");
        server.verify();
    }
}
