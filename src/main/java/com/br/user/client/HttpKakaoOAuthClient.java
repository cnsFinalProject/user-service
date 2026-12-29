package com.br.user.client;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.config.KakaoProperties;
import com.br.user.service.UserErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

@Slf4j
@Component
@Profile("!local & !test")
public class HttpKakaoOAuthClient implements KakaoOAuthClient {

    private final RestClient kauth;
    private final RestClient kapi;
    private final KakaoProperties properties;

    public HttpKakaoOAuthClient(
        @Qualifier("kauthRestClient") RestClient kauth,
        @Qualifier("kapiRestClient") RestClient kapi,
        KakaoProperties properties
    ) {
        this.kauth = kauth;
        this.kapi = kapi;
        this.properties = properties;
    }

    @Override
    public String fetchKakaoUserId(String authorizationCode, String redirectUri) {
        String accessToken = exchangeCode(authorizationCode, redirectUri);
        JsonNode id = readResponse(kapi.get()
            .uri("/v2/user/me")
            .headers(headers -> headers.setBearerAuth(accessToken)), false)
            .path("id");

        if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() <= 0) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return Long.toString(id.longValue());
    }

    private String exchangeCode(String authorizationCode, String redirectUri) {
        // HTTP 클라이언트의 디버그 출력에도 요청 본문이 노출되지 않도록 한다.
        var form = new LinkedMultiValueMap<String, String>() {
            @Override
            public String toString() {
                return "[카카오 인증 정보 비공개]";
            }
        };
        form.add("grant_type", "authorization_code");
        form.add("client_id", properties.restApiKey());
        form.add("redirect_uri", redirectUri);
        form.add("code", authorizationCode);
        if (!properties.clientSecret().isBlank()) {
            form.add("client_secret", properties.clientSecret());
        }

        JsonNode token = readResponse(kauth.post()
            .uri("/oauth/token")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(form), true)
            .path("access_token");
        if (!token.isString() || token.stringValue().isBlank()
            || token.stringValue().chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return token.stringValue();
    }

    private static JsonNode readResponse(RestClient.RequestHeadersSpec<?> request, boolean tokenEndpoint) {
        try {
            JsonNode response = request.retrieve()
                .onStatus(status -> !status.is2xxSuccessful(), (req, res) -> {
                    int statusCode = res.getStatusCode().value();
                    // 오류 본문에 인가 코드·시크릿 등이 포함될 수 있어 상태 코드만 남기고 본문은 버린다.
                    if (tokenEndpoint && statusCode == 401) {
                        log.error("카카오 토큰 요청 인증 오류(REST API 키·시크릿 설정 확인 필요): status={}", statusCode);
                        throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
                    }
                    if (statusCode == 429) {
                        log.warn("카카오 API 호출 제한: tokenEndpoint={}, status={}", tokenEndpoint, statusCode);
                        throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
                    }
                    if (res.getStatusCode().is4xxClientError()) {
                        throw new BusinessException(UserErrorCode.KAKAO_AUTH_FAILED);
                    }
                    log.error("카카오 API 서버 오류: tokenEndpoint={}, status={}", tokenEndpoint, statusCode);
                    throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
                })
                .body(JsonNode.class);
            if (response == null) {
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }
            return response;
        } catch (RestClientException | IllegalArgumentException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
    }
}
