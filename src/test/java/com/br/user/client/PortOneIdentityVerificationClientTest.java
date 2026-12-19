package com.br.user.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.IdentityVerificationRejectedException.Reason;
import com.br.user.config.PortOneProperties;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class PortOneIdentityVerificationClientTest {

    private static final String BASE_URL = "https://api.portone.io";
    private static final String TEST_SECRET = "fake-portone-secret-for-test";
    private static final String TEST_STORE_ID = "store-test-001";
    private static final String TEST_IV_ID = "iv_20261219_test0001";

    private TestFixture createFixture(String storeId) {
        PortOneProperties properties = new PortOneProperties(
            BASE_URL,
            TEST_SECRET,
            storeId,
            Duration.ofSeconds(3),
            Duration.ofSeconds(10)
        );
        RestClient.Builder builder = RestClient.builder()
            .baseUrl(properties.baseUrl())
            .defaultHeader(HttpHeaders.AUTHORIZATION, "PortOne " + properties.apiSecret())
            .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        PortOneIdentityVerificationClient client = new PortOneIdentityVerificationClient(builder.build(), properties);
        return new TestFixture(client, server);
    }

    @Test
    @DisplayName("VERIFIED 응답을 받으면 인증 헤더·storeId 쿼리를 전송하고 storeId 없는 공식 응답을 정상 매핑한다")
    void verified_응답을_정상_매핑한다() {
        TestFixture fixture = createFixture(TEST_STORE_ID);
        String body = """
            {
              "status": "VERIFIED",
              "id": "iv_20261219_test0001",
              "verifiedCustomer": {
                "ci": "fake-ci-value-0001",
                "name": "테스트사용자",
                "birthDate": "1995-05-14",
                "phoneNumber": "01000001111"
              },
              "verifiedAt": "2026-12-19T01:23:45Z"
            }
            """;

        fixture.server().expect(requestTo(BASE_URL + "/identity-verifications/" + TEST_IV_ID + "?storeId=" + TEST_STORE_ID))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "PortOne " + TEST_SECRET))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        VerifiedIdentity result = fixture.client().verify(TEST_IV_ID);

        fixture.server().verify();
        assertThat(result.identityVerificationId()).isEqualTo(TEST_IV_ID);
        assertThat(result.ci()).isEqualTo("fake-ci-value-0001");
        assertThat(result.name()).isEqualTo("테스트사용자");
        assertThat(result.birthDate()).isEqualTo(LocalDate.of(1995, 5, 14));
        assertThat(result.phoneNumber()).isEqualTo("01000001111");
        assertThat(result.verifiedAt()).isEqualTo(Instant.parse("2026-12-19T01:23:45Z"));
        assertThat(result.toString())
            .doesNotContain("fake-ci-value-0001")
            .doesNotContain("테스트사용자")
            .doesNotContain("1995-05-14")
            .doesNotContain("01000001111");
    }

    @Test
    @DisplayName("storeId 설정이 비어 있으면 쿼리 파라미터 없이 조회한다")
    void storeId_미설정시_쿼리없이_조회한다() {
        TestFixture fixture = createFixture("");
        String body = """
            {
              "status": "VERIFIED",
              "id": "iv_20261219_test0001",
              "verifiedCustomer": {
                "ci": "fake-ci-value-0002",
                "name": "테스트사용자",
                "birthDate": "1990-01-01",
                "phoneNumber": "01000002222"
              },
              "verifiedAt": "2026-12-19T02:00:00Z"
            }
            """;

        fixture.server().expect(requestTo(BASE_URL + "/identity-verifications/" + TEST_IV_ID))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        VerifiedIdentity result = fixture.client().verify(TEST_IV_ID);

        fixture.server().verify();
        assertThat(result.ci()).isEqualTo("fake-ci-value-0002");
    }

    @ParameterizedTest
    @ValueSource(strings = {"READY", "FAILED"})
    @DisplayName("인증 상태가 VERIFIED가 아니면 NOT_VERIFIED 사유로 거절한다")
    void 미완료_또는_실패_상태는_거절한다(String status) {
        TestFixture fixture = createFixture(null);
        String body = """
            {
              "status": "%s",
              "id": "iv_20261219_test0001"
            }
            """.formatted(status);

        fixture.server().expect(requestTo(BASE_URL + "/identity-verifications/" + TEST_IV_ID))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> fixture.client().verify(TEST_IV_ID))
            .isInstanceOf(IdentityVerificationRejectedException.class)
            .extracting(e -> ((IdentityVerificationRejectedException) e).getReason())
            .isEqualTo(Reason.NOT_VERIFIED);
    }

    @Test
    @DisplayName("응답 ID가 요청한 ID와 다르면 RESPONSE_MISMATCH로 거절한다")
    void 응답_ID_불일치는_거절한다() {
        TestFixture fixture = createFixture(null);
        String body = """
            {
              "status": "VERIFIED",
              "id": "iv_other_id",
              "verifiedCustomer": {
                "ci": "fake-ci",
                "name": "테스트사용자",
                "birthDate": "1995-05-14",
                "phoneNumber": "01000001111"
              },
              "verifiedAt": "2026-12-19T01:23:45Z"
            }
            """;

        fixture.server().expect(requestTo(BASE_URL + "/identity-verifications/" + TEST_IV_ID))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> fixture.client().verify(TEST_IV_ID))
            .isInstanceOf(IdentityVerificationRejectedException.class)
            .extracting(e -> ((IdentityVerificationRejectedException) e).getReason())
            .isEqualTo(Reason.RESPONSE_MISMATCH);
    }

    @Test
    @DisplayName("phoneNumber·name·birthDate가 없어도 ci와 verifiedAt이 있으면 정상 매핑한다 (INT-USR-04 호환)")
    void 선택필드_없이도_ci와_verifiedAt만으로_정상_매핑한다() {
        TestFixture fixture = createFixture(null);
        String body = """
            {
              "status": "VERIFIED",
              "id": "iv_20261219_test0001",
              "verifiedCustomer": {
                "ci": "fake-ci-only-0003"
              },
              "verifiedAt": "2026-12-19T03:00:00Z"
            }
            """;

        fixture.server().expect(requestTo(BASE_URL + "/identity-verifications/" + TEST_IV_ID))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        VerifiedIdentity result = fixture.client().verify(TEST_IV_ID);

        fixture.server().verify();
        assertThat(result.identityVerificationId()).isEqualTo(TEST_IV_ID);
        assertThat(result.ci()).isEqualTo("fake-ci-only-0003");
        assertThat(result.name()).isNull();
        assertThat(result.birthDate()).isNull();
        assertThat(result.phoneNumber()).isNull();
        assertThat(result.verifiedAt()).isEqualTo(Instant.parse("2026-12-19T03:00:00Z"));
    }

    @Test
    @DisplayName("VERIFIED 응답이라도 필수 식별 정보(ci)가 누락되면 INCOMPLETE_CUSTOMER로 거절한다")
    void 필수_본인정보_누락은_거절한다() {
        TestFixture fixture = createFixture(null);
        String body = """
            {
              "status": "VERIFIED",
              "id": "iv_20261219_test0001",
              "verifiedCustomer": {
                "ci": "",
                "name": "테스트사용자",
                "birthDate": "1995-05-14",
                "phoneNumber": "01000001111"
              },
              "verifiedAt": "2026-12-19T01:23:45Z"
            }
            """;

        fixture.server().expect(requestTo(BASE_URL + "/identity-verifications/" + TEST_IV_ID))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> fixture.client().verify(TEST_IV_ID))
            .isInstanceOf(IdentityVerificationRejectedException.class)
            .extracting(e -> ((IdentityVerificationRejectedException) e).getReason())
            .isEqualTo(Reason.INCOMPLETE_CUSTOMER);
    }

    @Test
    @DisplayName("생년월일 형식이 ISO 날짜가 아니면 INCOMPLETE_CUSTOMER로 거절한다")
    void 잘못된_생년월일_형식은_거절한다() {
        TestFixture fixture = createFixture(null);
        String body = """
            {
              "status": "VERIFIED",
              "id": "iv_20261219_test0001",
              "verifiedCustomer": {
                "ci": "fake-ci",
                "name": "테스트사용자",
                "birthDate": "19950514",
                "phoneNumber": "01000001111"
              },
              "verifiedAt": "2026-12-19T01:23:45Z"
            }
            """;

        fixture.server().expect(requestTo(BASE_URL + "/identity-verifications/" + TEST_IV_ID))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> fixture.client().verify(TEST_IV_ID))
            .isInstanceOf(IdentityVerificationRejectedException.class)
            .extracting(e -> ((IdentityVerificationRejectedException) e).getReason())
            .isEqualTo(Reason.INCOMPLETE_CUSTOMER);
    }

    @Test
    @DisplayName("포트원 404 응답은 NOT_FOUND 사유로 거절한다")
    void 포트원_404는_NOT_FOUND로_거절한다() {
        TestFixture fixture = createFixture(null);

        fixture.server().expect(requestTo(BASE_URL + "/identity-verifications/" + TEST_IV_ID))
            .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> fixture.client().verify(TEST_IV_ID))
            .isInstanceOf(IdentityVerificationRejectedException.class)
            .extracting(e -> ((IdentityVerificationRejectedException) e).getReason())
            .isEqualTo(Reason.NOT_FOUND);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 429, 500, 502, 503})
    @DisplayName("포트원 요청/설정 오류(400/401/403), 한도 초과(429), 서버 오류(5xx)는 503 UPSTREAM_UNAVAILABLE로 변환한다")
    void 포트원_장애_및_요청설정오류는_UPSTREAM_UNAVAILABLE로_변환한다(int statusCode) {
        TestFixture fixture = createFixture(null);

        fixture.server().expect(requestTo(BASE_URL + "/identity-verifications/" + TEST_IV_ID))
            .andRespond(withStatus(HttpStatus.valueOf(statusCode)));

        assertThatThrownBy(() -> fixture.client().verify(TEST_IV_ID))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @Test
    @DisplayName("네트워크 장애나 타임아웃 발생 시 503 UPSTREAM_UNAVAILABLE로 변환한다")
    void 통신_오류는_UPSTREAM_UNAVAILABLE로_변환한다() {
        TestFixture fixture = createFixture(null);

        fixture.server().expect(requestTo(BASE_URL + "/identity-verifications/" + TEST_IV_ID))
            .andRespond(request -> {
                throw new IOException("Read timed out");
            });

        assertThatThrownBy(() -> fixture.client().verify(TEST_IV_ID))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "../secret", "iv/123", "iv?a=b", "iv with space"})
    @DisplayName("허용되지 않는 형식의 identityVerificationId는 외부 호출 없이 400 VALIDATION_FAILED로 거절한다")
    void 잘못된_인증ID_형식은_즉시_거절한다(String invalidId) {
        TestFixture fixture = createFixture(null);

        assertThatThrownBy(() -> fixture.client().verify(invalidId))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.VALIDATION_FAILED);
        fixture.server().verify();
    }

    private record TestFixture(PortOneIdentityVerificationClient client, MockRestServiceServer server) {
    }
}
