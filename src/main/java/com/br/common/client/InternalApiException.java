package com.br.common.client;

import com.br.common.error.BusinessException;
import java.util.Map;

/**
 * 다른 서비스의 /internal/** 가 4xx 오류로 답했다.
 * BusinessException이라 잡지 않으면 같은 코드와 상태로 앱에 나간다.
 *
 * <pre>
 * try {
 *     userClient.summary(userId);
 * } catch (InternalApiException e) {
 *     if (e.is("NOT_FOUND")) {
 *         throw new BusinessException(CommonErrorCode.NOT_PARTY);
 *     }
 *     throw e;
 * }
 * </pre>
 */
public class InternalApiException extends BusinessException {

    public InternalApiException(RemoteErrorCode errorCode, Map<String, Object> details) {
        super(errorCode, errorCode.message(), details);
    }

    /** 상대가 보낸 오류 코드 이름이 이것인가 */
    public boolean is(String code) {
        return getErrorCode().name().equals(code);
    }
}
