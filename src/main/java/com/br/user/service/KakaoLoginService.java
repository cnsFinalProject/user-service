package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.KakaoOAuthClient;
import com.br.user.config.KakaoProperties;
import com.br.user.dto.KakaoLoginRequest;
import com.br.user.dto.LoginResponse;
import com.br.user.entity.CredentialType;
import com.br.user.entity.MemberCredential;
import com.br.user.repository.MemberCredentialRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class KakaoLoginService {

    private final KakaoOAuthClient kakaoOAuthClient;
    private final KakaoProperties kakaoProperties;
    private final MemberCredentialRepository credentials;
    private final LoginSessionService loginSessionService;

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public LoginResponse login(KakaoLoginRequest request, String deviceId) {
        if (!kakaoProperties.isAllowedRedirectUri(request.redirectUri())) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
        String kakaoUserId = kakaoOAuthClient.fetchKakaoUserId(request.authorizationCode(), request.redirectUri());
        MemberCredential credential = credentials.findByCertTypeCdAndOffrMbrNo(CredentialType.KAKAO, kakaoUserId)
            .orElseThrow(() -> new BusinessException(UserErrorCode.KAKAO_NOT_LINKED));

        return loginSessionService.issueSession(credential.getMbrSn(), credential.getSn(), deviceId, false);
    }
}
