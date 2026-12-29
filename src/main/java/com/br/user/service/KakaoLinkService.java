package com.br.user.service;

import com.br.common.auth.AuthUser;
import com.br.common.auth.UserRole;
import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.KakaoOAuthClient;
import com.br.user.dto.KakaoLinkRequest;
import com.br.user.dto.KakaoLinkResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class KakaoLinkService {

    private final KakaoOAuthClient kakaoOAuthClient;
    private final KakaoLinkPersistenceService persistence;

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public KakaoLinkResponse link(AuthUser user, KakaoLinkRequest request) {
        if (user.role() != UserRole.USER) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        persistence.checkLinkable(user.userId());

        // 사전 조회를 끝낸 뒤 일회용 인가 코드를 교환한다. 외부 호출 중에는 회원 행을 잠그지 않는다.
        String kakaoUserId = kakaoOAuthClient.fetchKakaoUserId(request.authorizationCode(), request.redirectUri());
        try {
            persistence.saveLink(user.userId(), kakaoUserId);
        } catch (DataIntegrityViolationException e) {
            // 저장 트랜잭션 롤백 후 두 유일 키의 충돌 여부를 확인한다.
            if (persistence.hasConflict(user.userId(), kakaoUserId)) {
                throw new BusinessException(UserErrorCode.KAKAO_ALREADY_LINKED);
            }
            throw e;
        }
        return new KakaoLinkResponse(true);
    }
}
