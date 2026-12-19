package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.IdentityVerificationClient;
import com.br.user.client.IdentityVerificationRejectedException;
import com.br.user.client.IdentityVerificationRejectedException.Reason;
import com.br.user.client.VerifiedIdentity;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
@DisplayName("공용 본인인증 서비스 단위 테스트")
class IdentityVerificationServiceTest {

    @Mock
    private IdentityVerificationClient identityVerificationClient;

    @InjectMocks
    private IdentityVerificationService identityVerificationService;

    @Test
    @DisplayName("포트원 클라이언트가 정상 검증 결과를 반환하면 그대로 돌려준다")
    void 정상_본인인증_결과를_반환한다() {
        VerifiedIdentity expected = new VerifiedIdentity(
            "iv_test_001",
            "fake-ci-001",
            null,
            null,
            null,
            Instant.parse("2026-12-19T04:00:00Z")
        );
        given(identityVerificationClient.verify("iv_test_001")).willReturn(expected);

        VerifiedIdentity actual = identityVerificationService.verify("iv_test_001");

        assertThat(actual).isEqualTo(expected);
    }

    @ParameterizedTest
    @EnumSource(Reason.class)
    @DisplayName("클라이언트의 모든 거절 사유는 422 IDENTITY_NOT_VERIFIED로 변환한다")
    void 인증_거절_예외는_422_IDENTITY_NOT_VERIFIED로_변환한다(Reason reason) {
        given(identityVerificationClient.verify("iv_rejected"))
            .willThrow(new IdentityVerificationRejectedException(reason, "거절"));

        assertThatThrownBy(() -> identityVerificationService.verifyForSignup("iv_rejected"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                BusinessException be = (BusinessException) ex;
                assertThat(be.getErrorCode()).isEqualTo(UserErrorCode.IDENTITY_NOT_VERIFIED);
                assertThat(be.getErrorCode().status()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
            });
    }

    @Test
    @DisplayName("외부 장애(503 UPSTREAM_UNAVAILABLE)는 그대로 전파한다")
    void 외부_장애는_503으로_그대로_전파한다() {
        given(identityVerificationClient.verify("iv_timeout"))
            .willThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        assertThatThrownBy(() -> identityVerificationService.verify("iv_timeout"))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }
}
