package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.VerifiedIdentity;
import com.br.user.dto.CheckIdentityVerificationRequest;
import com.br.user.dto.CheckIdentityVerificationResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("INT-USR-04 서명자 본인인증 CI 대조 서비스 단위 테스트")
class SignerIdentityCheckServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-25T02:00:00Z");
    private static final Instant VERIFIED_AT = NOW.minusSeconds(30);
    private static final String CI_HASH = "ci-hash-member-10";

    @Mock
    private IdentityVerificationService identityVerificationService;
    @Mock
    private SignerIdentityCheckPersistenceService persistenceService;
    @Mock
    private PiiCryptoService piiCryptoService;

    private SignerIdentityCheckService service;

    @BeforeEach
    void setUp() {
        service = new SignerIdentityCheckService(
            identityVerificationService,
            persistenceService,
            piiCryptoService,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void 포트원_인증_완료_CI_일치_이력_기록_성공시_match_true와_verifiedAt을_반환한다() {
        when(persistenceService.findActiveMemberCiHash(10L)).thenReturn(Optional.of(CI_HASH));
        when(identityVerificationService.verify("iv_sign_01"))
            .thenReturn(new VerifiedIdentity("iv_sign_01", "raw-ci", null, null, null, VERIFIED_AT));
        when(piiCryptoService.hashCi("raw-ci")).thenReturn(CI_HASH);
        when(persistenceService.recordOrVerifySignHistory(10L, CI_HASH, "iv_sign_01", VERIFIED_AT, NOW))
            .thenReturn(true);

        CheckIdentityVerificationResponse res = service.checkSignerIdentity(
            new CheckIdentityVerificationRequest(" iv_sign_01 ", 10L)
        );

        assertThat(res.match()).isTrue();
        assertThat(res.verifiedAt()).isEqualTo(VERIFIED_AT);
    }

    @Test
    void 포트원_미완료_거절은_match_false를_반환하고_503_장애는_그대로_전파한다() {
        when(persistenceService.findActiveMemberCiHash(10L)).thenReturn(Optional.of(CI_HASH));
        when(identityVerificationService.verify("iv_fail"))
            .thenThrow(new BusinessException(UserErrorCode.IDENTITY_NOT_VERIFIED));

        CheckIdentityVerificationResponse rejected = service.checkSignerIdentity(
            new CheckIdentityVerificationRequest("iv_fail", 10L)
        );
        assertThat(rejected.match()).isFalse();
        assertThat(rejected.verifiedAt()).isNull();

        when(identityVerificationService.verify("iv_timeout"))
            .thenThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        assertThatThrownBy(() -> service.checkSignerIdentity(
            new CheckIdentityVerificationRequest("iv_timeout", 10L)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @Test
    void CI_불일치_또는_10분_초과_또는_타회원_재사용은_match_false를_반환한다() {
        when(persistenceService.findActiveMemberCiHash(10L)).thenReturn(Optional.of(CI_HASH));

        // 1) CI 불일치
        when(identityVerificationService.verify("iv_diff_ci"))
            .thenReturn(new VerifiedIdentity("iv_diff_ci", "other-ci", null, null, null, VERIFIED_AT));
        when(piiCryptoService.hashCi("other-ci")).thenReturn("other-ci-hash");
        assertThat(service.checkSignerIdentity(new CheckIdentityVerificationRequest("iv_diff_ci", 10L)).match())
            .isFalse();

        // 2) 10분 초과
        Instant expiredAt = NOW.minus(Duration.ofMinutes(10)).minusSeconds(1);
        when(identityVerificationService.verify("iv_old"))
            .thenReturn(new VerifiedIdentity("iv_old", "raw-ci", null, null, null, expiredAt));
        assertThat(service.checkSignerIdentity(new CheckIdentityVerificationRequest("iv_old", 10L)).match())
            .isFalse();

        // 3) 타 회원·타 목적 재사용 차단
        when(identityVerificationService.verify("iv_replay"))
            .thenReturn(new VerifiedIdentity("iv_replay", "raw-ci", null, null, null, VERIFIED_AT));
        when(piiCryptoService.hashCi("raw-ci")).thenReturn(CI_HASH);
        when(persistenceService.recordOrVerifySignHistory(10L, CI_HASH, "iv_replay", VERIFIED_AT, NOW))
            .thenReturn(false);
        assertThat(service.checkSignerIdentity(new CheckIdentityVerificationRequest("iv_replay", 10L)).match())
            .isFalse();
    }

    @Test
    void 비활성_회원은_포트원_외부_호출_없이_즉시_match_false를_반환한다() {
        when(persistenceService.findActiveMemberCiHash(99L)).thenReturn(Optional.empty());

        CheckIdentityVerificationResponse res = service.checkSignerIdentity(
            new CheckIdentityVerificationRequest("iv_any", 99L)
        );

        assertThat(res.match()).isFalse();
        assertThat(res.verifiedAt()).isNull();
        verifyNoInteractions(identityVerificationService);
    }
}
