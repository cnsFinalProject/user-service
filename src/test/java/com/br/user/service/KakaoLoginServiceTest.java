package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.KakaoOAuthClient;
import com.br.user.dto.KakaoLoginRequest;
import com.br.user.dto.LoginResponse;
import com.br.user.entity.CredentialType;
import com.br.user.entity.MemberCredential;
import com.br.user.repository.MemberCredentialRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class KakaoLoginServiceTest {

    private static final KakaoLoginRequest REQUEST = new KakaoLoginRequest("test-code", "app://callback");

    @Mock
    private KakaoOAuthClient kakao;
    @Mock
    private MemberCredentialRepository credentials;
    @Mock
    private LoginSessionService sessions;
    @InjectMocks
    private KakaoLoginService service;

    @Test
    void 연동된_카카오_인증수단으로_가입대기를_허용하지_않고_세션을_발급한다() {
        MemberCredential credential = MemberCredential.builder()
            .mbrSn(10L).certTypeCd(CredentialType.KAKAO).offrMbrNo("999").build();
        ReflectionTestUtils.setField(credential, "sn", 20L);
        when(kakao.fetchKakaoUserId("test-code", "app://callback")).thenReturn("999");
        when(credentials.findByCertTypeCdAndOffrMbrNo(CredentialType.KAKAO, "999"))
            .thenReturn(Optional.of(credential));
        var response = new LoginResponse(null, "ACTIVE", "NONE", true);
        when(sessions.issueSession(10L, 20L, "device", false)).thenReturn(response);

        assertThat(service.login(REQUEST, "device")).isSameAs(response);
        assertThat(REQUEST.toString()).doesNotContain(REQUEST.authorizationCode());
    }

    @Test
    void 연동되지_않은_계정은_회원가입이나_세션_발급을_하지_않는다() {
        when(kakao.fetchKakaoUserId("test-code", "app://callback")).thenReturn("999");
        assertThatThrownBy(() -> service.login(REQUEST, null))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(UserErrorCode.KAKAO_NOT_LINKED));
        verifyNoInteractions(sessions);
    }

    @Test
    void 카카오_장애시_인증수단을_조회하지_않는다() {
        when(kakao.fetchKakaoUserId("test-code", "app://callback"))
            .thenThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));
        assertThatThrownBy(() -> service.login(REQUEST, null))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE));
        verifyNoInteractions(credentials, sessions);
    }
}
