package com.br.user.client;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.service.UserErrorCode;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("local | test")
public class MockKakaoOAuthClient implements KakaoOAuthClient {

    @Override
    public String fetchKakaoUserId(String accessToken) {
        if (accessToken == null || accessToken.isBlank() || accessToken.startsWith("invalid")) {
            throw new BusinessException(UserErrorCode.KAKAO_AUTH_FAILED);
        }
        if (accessToken.startsWith("upstream-error")) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        UUID id = UUID.nameUUIDFromBytes(accessToken.getBytes(StandardCharsets.UTF_8));
        return new BigInteger(id.toString().replace("-", ""), 16).toString();
    }
}
