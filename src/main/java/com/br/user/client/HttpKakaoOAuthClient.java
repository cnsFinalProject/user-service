package com.br.user.client;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.config.KakaoProperties;
import com.br.user.service.UserErrorCode;
import java.util.concurrent.Semaphore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

@Slf4j
@Component
@Profile("!local & !test")
public class HttpKakaoOAuthClient implements KakaoOAuthClient {

    /** 무효 토큰 폭주·외부 지연 시 스레드 풀 고갈과 카카오 API 장애 전파를 막기 위한 동시 외부 호출 상한 */
    static final int DEFAULT_MAX_CONCURRENT_REQUESTS = 20;

    private final RestClient kapi;
    private final KakaoProperties properties;
    private final Semaphore concurrencyLimit;

    @Autowired
    public HttpKakaoOAuthClient(
        @Qualifier("kapiRestClient") RestClient kapi,
        KakaoProperties properties
    ) {
        this(kapi, properties, DEFAULT_MAX_CONCURRENT_REQUESTS);
    }

    HttpKakaoOAuthClient(RestClient kapi, KakaoProperties properties, int maxConcurrentRequests) {
        if (maxConcurrentRequests <= 0) {
            throw new IllegalArgumentException("카카오 API 동시 호출 상한은 1 이상이어야 합니다.");
        }
        this.kapi = kapi;
        this.properties = properties;
        this.concurrencyLimit = new Semaphore(maxConcurrentRequests);
    }

    @Override
    public String fetchKakaoUserId(String accessToken) {
        if (accessToken == null || accessToken.isBlank()
            || accessToken.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(UserErrorCode.KAKAO_AUTH_FAILED);
        }

        if (!concurrencyLimit.tryAcquire()) {
            log.warn("카카오 API 동시 호출 상한 초과로 요청을 차단했습니다.");
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        try {
            JsonNode body = readResponse(kapi.get()
                .uri("/v1/user/access_token_info")
                .headers(headers -> headers.setBearerAuth(accessToken)));

            JsonNode appId = body.path("app_id");
            if (!appId.isIntegralNumber() || !appId.canConvertToLong()
                || properties.appId() == null || appId.longValue() != properties.appId()) {
                log.warn("카카오 액세스 토큰 app_id 불일치 또는 누락");
                throw new BusinessException(UserErrorCode.KAKAO_AUTH_FAILED);
            }

            JsonNode id = body.path("id");
            if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() <= 0) {
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }
            return Long.toString(id.longValue());
        } finally {
            concurrencyLimit.release();
        }
    }

    private static JsonNode readResponse(RestClient.RequestHeadersSpec<?> request) {
        try {
            JsonNode response = request.retrieve()
                .onStatus(status -> !status.is2xxSuccessful(), (req, res) -> {
                    int statusCode = res.getStatusCode().value();
                    // 오류 본문에 토큰 등이 포함될 수 있어 상태 코드만 남기고 본문은 버린다.
                    if (statusCode == 429) {
                        log.warn("카카오 API 호출 제한: status={}", statusCode);
                        throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
                    }
                    if (res.getStatusCode().is4xxClientError()) {
                        throw new BusinessException(UserErrorCode.KAKAO_AUTH_FAILED);
                    }
                    log.error("카카오 API 서버 오류: status={}", statusCode);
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
