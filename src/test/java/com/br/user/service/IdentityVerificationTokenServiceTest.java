package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.VerifiedIdentity;
import com.br.user.dto.IdentityVerificationTokenRequest;
import com.br.user.dto.IdentityVerificationTokenResponse;
import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.VerificationTokenRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("API-USR-16 공용 포트원 본인인증 확인 토큰 발급 서비스 단위 테스트")
class IdentityVerificationTokenServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-22T02:00:00Z");
    private static final Instant VERIFIED_AT = Instant.parse("2026-12-22T01:59:30Z");
    private static final String CI_HASH = "a".repeat(64);

    @Mock
    private IdentityVerificationService identityVerificationService;

    @Mock
    private IdentityVerificationPersistenceService persistenceService;

    @Mock
    private VerificationTokenRepository verificationTokenRepository;

    @Mock
    private PiiCryptoService piiCryptoService;

    private IdentityVerificationTokenService service;

    @BeforeEach
    void setUp() {
        service = new IdentityVerificationTokenService(
            identityVerificationService,
            persistenceService,
            verificationTokenRepository,
            piiCryptoService,
            Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
        );
    }

    @Test
    @DisplayName("FIND_LOGIN_ID 성공 시 5분 확인 토큰과 마스킹 본인 정보를 반환하고 감사 이력을 저장한다")
    void 아이디_찾기_본인인증_확인_토큰을_발급한다() {
        Member member = activeMember(10L, CI_HASH);
        when(identityVerificationService.verifyForRecovery("iv_find_01")).thenReturn(verifiedIdentity("iv_find_01"));
        when(piiCryptoService.hashCi("raw-ci-value")).thenReturn(CI_HASH);
        when(persistenceService.findActiveMemberByCiHash(CI_HASH)).thenReturn(Optional.of(member));
        when(verificationTokenRepository.claimIdentityVerificationId("iv_find_01", IdentityVerificationTokenService.USED_IDENTITY_ID_TTL))
            .thenReturn(true);
        when(verificationTokenRepository.issue(
            IdentityVerificationPurpose.FIND_LOGIN_ID,
            CI_HASH,
            10L,
            FIXED_NOW,
            IdentityVerificationTokenService.VERIFICATION_TOKEN_TTL
        )).thenReturn("vt_find_token");

        IdentityVerificationTokenResponse response = service.issueVerificationToken(
            null,
            new IdentityVerificationTokenRequest("iv_find_01", IdentityVerificationPurpose.FIND_LOGIN_ID, null)
        );

        assertThat(response.verificationToken()).isEqualTo("vt_find_token");
        assertThat(response.name()).isEqualTo("홍길동");
        assertThat(response.birthDateMasked()).isEqualTo("1997.05.**");
        assertThat(response.phoneMasked()).isEqualTo("010-****-5678");
        verify(persistenceService).recordVerificationSuccess(
            10L,
            IdentityVerificationPurpose.FIND_LOGIN_ID,
            "iv_find_01",
            VERIFIED_AT,
            FIXED_NOW
        );
    }

    @Test
    @DisplayName("포트원 503 장애 시 거래 ID를 선점하지 않고 확인 토큰도 발급하지 않는다 (재조회 허용)")
    void 포트원_503이면_거래_ID를_선점하지_않고_503을_전파한다() {
        when(identityVerificationService.verifyForRecovery("iv_timeout_01"))
            .thenThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        assertThatThrownBy(() -> service.issueVerificationToken(
            null,
            new IdentityVerificationTokenRequest("iv_timeout_01", IdentityVerificationPurpose.FIND_LOGIN_ID, null)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        verify(verificationTokenRepository, never()).claimIdentityVerificationId(any(), any());
        verify(verificationTokenRepository, never()).issue(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("이미 사용된 포트원 거래 ID를 재사용하면 422 IDENTITY_NOT_VERIFIED로 차단한다")
    void 이미_사용된_포트원_거래_ID는_422로_차단한다() {
        when(identityVerificationService.verifyForRecovery("iv_replay_01")).thenReturn(verifiedIdentity("iv_replay_01"));
        when(piiCryptoService.hashCi("raw-ci-value")).thenReturn(CI_HASH);
        when(persistenceService.findActiveMemberByCiHash(CI_HASH)).thenReturn(Optional.empty());
        when(verificationTokenRepository.claimIdentityVerificationId("iv_replay_01", IdentityVerificationTokenService.USED_IDENTITY_ID_TTL))
            .thenReturn(false);

        assertThatThrownBy(() -> service.issueVerificationToken(
            null,
            new IdentityVerificationTokenRequest("iv_replay_01", IdentityVerificationPurpose.FIND_LOGIN_ID, null)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.IDENTITY_NOT_VERIFIED);

        verify(verificationTokenRepository, never()).issue(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("RESET_PIN 요청에 X-User-Id가 없으면 401 UNAUTHENTICATED를 반환한다")
    void PIN_재설정_본인인증은_비로그인_요청을_401로_거절한다() {
        assertThatThrownBy(() -> service.issueVerificationToken(
            null,
            new IdentityVerificationTokenRequest("iv_pin_01", IdentityVerificationPurpose.RESET_PIN, null)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.UNAUTHENTICATED);

        verify(identityVerificationService, never()).verifyForRecovery(any());
    }

    @Test
    @DisplayName("RESET_PIN에서 로그인 회원과 인증 CI가 다르면 403 IDENTITY_MISMATCH를 반환한다")
    void PIN_재설정에서_CI가_다르면_403을_반환한다() {
        Member otherMember = activeMember(77L, "b".repeat(64));
        when(identityVerificationService.verifyForRecovery("iv_pin_02")).thenReturn(verifiedIdentity("iv_pin_02"));
        when(piiCryptoService.hashCi("raw-ci-value")).thenReturn(CI_HASH);
        when(persistenceService.findActiveMemberById(77L)).thenReturn(Optional.of(otherMember));

        assertThatThrownBy(() -> service.issueVerificationToken(
            "77",
            new IdentityVerificationTokenRequest("iv_pin_02", IdentityVerificationPurpose.RESET_PIN, null)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.IDENTITY_MISMATCH);

        verify(verificationTokenRepository, never()).claimIdentityVerificationId(any(), any());
    }

    @Test
    @DisplayName("RESET_PASSWORD에 loginId를 넘겼는데 주인이 다르면 403 IDENTITY_MISMATCH를 반환한다")
    void 비밀번호_재설정에서_loginId_주인이_다르면_403을_반환한다() {
        Member otherMember = activeMember(20L, "c".repeat(64));
        when(identityVerificationService.verifyForRecovery("iv_pw_01")).thenReturn(verifiedIdentity("iv_pw_01"));
        when(piiCryptoService.hashCi("raw-ci-value")).thenReturn(CI_HASH);
        when(persistenceService.findActiveLocalMemberByLoginId("baro2026")).thenReturn(Optional.of(otherMember));

        assertThatThrownBy(() -> service.issueVerificationToken(
            null,
            new IdentityVerificationTokenRequest("iv_pw_01", IdentityVerificationPurpose.RESET_PASSWORD, "baro2026")
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.IDENTITY_MISMATCH);

        verify(verificationTokenRepository, never()).claimIdentityVerificationId(any(), any());
    }

    @Test
    @DisplayName("verifiedAt이 10분을 초과한 오래된 본인인증은 Valkey 선점 전에 422 IDENTITY_NOT_VERIFIED로 거절한다")
    void 완료_시각이_10분을_초과한_본인인증은_422로_거절한다() {
        VerifiedIdentity stale = new VerifiedIdentity(
            "iv_stale_01",
            "raw-ci-value",
            "홍길동",
            LocalDate.of(1997, 5, 14),
            "01012345678",
            FIXED_NOW.minusSeconds(601)
        );
        when(identityVerificationService.verifyForRecovery("iv_stale_01")).thenReturn(stale);

        assertThatThrownBy(() -> service.issueVerificationToken(
            null,
            new IdentityVerificationTokenRequest("iv_stale_01", IdentityVerificationPurpose.RESET_PASSWORD, null)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.IDENTITY_NOT_VERIFIED);

        verify(verificationTokenRepository, never()).claimIdentityVerificationId(any(), any());
        verify(verificationTokenRepository, never()).issue(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("허용되지 않은 purpose(SIGNUP 등)는 400 VALIDATION_FAILED로 거절한다")
    void 허용되지_않은_용도는_400으로_거절한다() {
        assertThatThrownBy(() -> service.issueVerificationToken(
            null,
            new IdentityVerificationTokenRequest("iv_signup_01", IdentityVerificationPurpose.SIGNUP, null)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.VALIDATION_FAILED);
    }

    private static VerifiedIdentity verifiedIdentity(String id) {
        return new VerifiedIdentity(
            id,
            "raw-ci-value",
            "홍길동",
            LocalDate.of(1997, 5, 14),
            "01012345678",
            VERIFIED_AT
        );
    }

    private static Member activeMember(Long sn, String ciHash) {
        Member member = Member.builder()
            .rlnm("홍길동")
            .brdt(LocalDate.of(1997, 5, 14))
            .ciHash(ciHash)
            .sttsCd(MemberStatus.ACTIVE)
            .crtDt(Instant.parse("2026-12-01T00:00:00Z"))
            .build();
        ReflectionTestUtils.setField(member, "sn", sn);
        return member;
    }
}
