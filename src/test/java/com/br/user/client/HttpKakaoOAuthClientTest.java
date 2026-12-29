package com.br.user.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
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
import java.util.List;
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
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

class HttpKakaoOAuthClientTest {

    private static final String TOKEN_URL = "https://kauth.kakao.com/oauth/token";
    private static final String USER_URL = "https://kapi.kakao.com/v2/user/me";
    private static final String REDIRECT = "https://app.example/login?x=1&y=%20";
    private static final String TOKEN_BODY = """
        {"access_token":"fake-token","expires_in":3600}
        """;

    private final RestClient.Builder auth = RestClient.builder().baseUrl("https://kauth.kakao.com");
    private final RestClient.Builder api = RestClient.builder().baseUrl("https://kapi.kakao.com");
    private final MockRestServiceServer authServer = MockRestServiceServer.bindTo(auth).build();
    private final MockRestServiceServer apiServer = MockRestServiceServer.bindTo(api).build();

    private HttpKakaoOAuthClient client(String secret) {
        var properties = new KakaoProperties(null, null, "fake-key", secret, null, null, List.of(REDIRECT));
        assertThat(properties.toString()).doesNotContain("fake-key", "fake-secret");
        return new HttpKakaoOAuthClient(auth.build(), api.build(), properties);
    }

    @ParameterizedTest
    @ValueSource(strings = {"fake-secret", " "})
    void 인가_코드와_선택_비밀값을_폼으로_보내고_토큰으로_회원번호를_조회한다(String secret) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "authorization_code");
        form.add("client_id", "fake-key");
        form.add("redirect_uri", REDIRECT);
        form.add("code", "fake-code+&=");
        if (!secret.isBlank()) {
            form.add("client_secret", secret);
        }
        authServer.expect(requestTo(TOKEN_URL))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
            .andExpect(content().formData(form))
            .andRespond(withSuccess(TOKEN_BODY, MediaType.APPLICATION_JSON));
        apiServer.expect(requestTo(USER_URL))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer fake-token"))
            .andRespond(withSuccess("{\"id\":9876543210}", MediaType.APPLICATION_JSON));

        assertThat(client(secret).fetchKakaoUserId("fake-code+&=", REDIRECT)).isEqualTo("9876543210");
        authServer.verify();
        apiServer.verify();
    }

    @ParameterizedTest
    @CsvSource({
        "true, BAD_REQUEST, KAKAO_AUTH_FAILED",
        "true, UNAUTHORIZED, UPSTREAM_UNAVAILABLE",
        "false, UNAUTHORIZED, KAKAO_AUTH_FAILED",
        "true, TOO_MANY_REQUESTS, UPSTREAM_UNAVAILABLE",
        "false, TOO_MANY_REQUESTS, UPSTREAM_UNAVAILABLE",
        "true, BAD_GATEWAY, UPSTREAM_UNAVAILABLE",
        "false, SERVICE_UNAVAILABLE, UPSTREAM_UNAVAILABLE"
    })
    void 양쪽_API의_오류_상태를_변환하고_본문은_버린다(boolean tokenStep, HttpStatus status, String expectedName) {
        ErrorCode expected = expectedName.equals("KAKAO_AUTH_FAILED")
            ? UserErrorCode.KAKAO_AUTH_FAILED
            : CommonErrorCode.UPSTREAM_UNAVAILABLE;
        failAt(tokenStep, withStatus(status).body("fake-code fake-key fake-secret fake-token"), expected);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void 각_단계의_통신_시간초과는_재시도하지_않고_503으로_변환한다(boolean tokenStep) {
        failAt(tokenStep, withException(new SocketTimeoutException("fake-code")), CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "{", "{\"access_token\":\" \"}", "{\"access_token\":123}"})
    void 잘못된_토큰_응답으로_회원_조회를_하지_않는다(String body) {
        failAt(true, withSuccess(body, MediaType.APPLICATION_JSON), CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "{\"id\":null}", "{\"id\":0}", "{\"id\":-1}", "{\"id\":1.2}", "{\"id\":\"1\"}", "{\"id\":9223372036854775808}"})
    void 양의_정수_회원번호가_없으면_503을_반환한다(String body) {
        failAt(false, withSuccess(body, MediaType.APPLICATION_JSON), CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    private void failAt(boolean tokenStep, ResponseCreator failure, ErrorCode expected) {
        if (tokenStep) {
            authServer.expect(requestTo(TOKEN_URL)).andRespond(failure);
        } else {
            authServer.expect(requestTo(TOKEN_URL)).andRespond(withSuccess(TOKEN_BODY, MediaType.APPLICATION_JSON));
            apiServer.expect(requestTo(USER_URL)).andRespond(failure);
        }
        var client = client("fake-secret");
        assertThatThrownBy(() -> client.fetchKakaoUserId("fake-code", REDIRECT))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(expected))
            .hasNoCause()
            .hasMessageNotContaining("fake-");
        authServer.verify();
        apiServer.verify();
    }

    @Test
    void 실제_연동은_키와_허용_리다이렉트_주소와_두_서버의_보안_주소가_필수다() {
        var config = new KakaoClientConfig();
        var missingKey = new KakaoProperties(null, null, " ", null, null, null, List.of(REDIRECT));
        var missingRedirect = new KakaoProperties(null, null, "fake-key", null, null, null, List.of());
        var insecure = new KakaoProperties("http://auth.example", "https:///missing", "fake-key", null, null, null, List.of(REDIRECT));
        assertThatThrownBy(() -> config.kauthRestClient(missingKey)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> config.kauthRestClient(missingRedirect)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> config.kauthRestClient(insecure)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> config.kapiRestClient(insecure)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 모의_클라이언트는_같은_코드에_같은_번호를_부여하고_실패를_구분한다() {
        var mock = new MockKakaoOAuthClient();
        assertThat(mock.fetchKakaoUserId("mock-kakao-code", REDIRECT))
            .matches("[1-9][0-9]*").isEqualTo(mock.fetchKakaoUserId("mock-kakao-code", REDIRECT));
        assertThatThrownBy(() -> mock.fetchKakaoUserId("invalid-code", REDIRECT))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(UserErrorCode.KAKAO_AUTH_FAILED));
        assertThatThrownBy(() -> mock.fetchKakaoUserId("upstream-error-test", REDIRECT))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE));
    }
}
