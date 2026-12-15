package com.br.common.client;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.ErrorResponse;
import feign.Response;
import feign.codec.ErrorDecoder;
import java.io.InputStream;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

/**
 * 다른 서비스가 오류로 답했을 때 어떤 예외로 바꿀지 정한다.
 *
 * <ul>
 *   <li>4xx이고 본문이 명세의 Error 모양이면 InternalApiException. 코드, 상태, 문장, details를 그대로 싣는다.
 *       잡지 않으면 앱에도 같은 오류가 나간다. 다르게 답해야 하면 부르는 쪽에서 잡아서 바꾼다.</li>
 *   <li>5xx는 UPSTREAM_UNAVAILABLE(503).</li>
 *   <li>4xx인데 Error 모양이 아니면 주소나 설정을 잘못 쓴 것이라 INTERNAL_ERROR(500).</li>
 * </ul>
 * 시간 초과와 연결 실패는 여기로 오지 않고 GlobalExceptionHandler가 UPSTREAM_UNAVAILABLE로 바꾼다.
 */
class InternalApiErrorDecoder implements ErrorDecoder {

    private static final Logger log = LoggerFactory.getLogger(InternalApiErrorDecoder.class);
    private static final int MAX_BODY_BYTES = 16 * 1024;

    private final JsonMapper jsonMapper;

    InternalApiErrorDecoder(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    public Exception decode(String methodKey, Response response) {
        HttpStatus status = HttpStatus.resolve(response.status());
        if (status == null || status.is5xxServerError()) {
            log.warn("내부 호출 실패 {} status={}", methodKey, response.status());
            return new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }

        ErrorResponse body = readErrorBody(response);
        if (body == null || body.code() == null) {
            log.error("내부 호출이 명세에 없는 오류 본문으로 답함 {} status={}", methodKey, response.status());
            return new BusinessException(CommonErrorCode.INTERNAL_ERROR);
        }

        log.info("내부 호출 오류 {} {} {}", methodKey, response.status(), body.code());
        return new InternalApiException(
                new RemoteErrorCode(body.code(), status, body.message()),
                body.details() == null ? Map.of() : body.details());
    }

    private ErrorResponse readErrorBody(Response response) {
        if (response.body() == null) {
            return null;
        }
        try (InputStream in = response.body().asInputStream()) {
            byte[] bytes = in.readNBytes(MAX_BODY_BYTES);
            return jsonMapper.readValue(bytes, ErrorResponse.class);
        } catch (Exception e) {
            return null;
        }
    }
}
