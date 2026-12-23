package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.ErrorCode;
import com.br.user.dto.TokenPair;
import com.br.user.dto.TokenRefreshRequest;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.service.JwtTokenIssuer.VerifiedRefreshToken;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;

@ExtendWith(MockitoExtension.class)
class TokenRefreshServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-23T01:00:00Z");
    private static final Duration ACCESS_TTL = Duration.ofMinutes(15);
    private static final Duration USER_REFRESH_TTL = Duration.ofDays(14);
    private static final TokenRefreshRequest REQUEST = new TokenRefreshRequest("old-rt");
    private static final TokenPair USER_TOKENS = new TokenPair(
        "new-at", NOW.plus(ACCESS_TTL), "new-rt", NOW.plus(USER_REFRESH_TTL)
    );

    @Mock
    private JwtTokenIssuer issuer;
    @Mock
    private MemberRepository members;
    @Mock
    private MemberSessionRepository sessions;
    @Mock
    private Clock advancingClock;

    private TokenRefreshService service;

    @BeforeEach
    void 준비한다() {
        service = new TokenRefreshService(issuer, members, sessions, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void 서명_검증에_실패하면_회원과_세션을_조회하지_않는다() {
        when(issuer.verifyRefreshToken("old-rt")).thenThrow(new BusinessException(CommonErrorCode.UNAUTHENTICATED));
        assertError(CommonErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(members, sessions);
    }

    @Test
    void 회원이_없으면_인증_실패를_반환한다() {
        when(issuer.verifyRefreshToken("old-rt"))
            .thenReturn(new VerifiedRefreshToken(42L, "sid", "USER", NOW.plus(USER_REFRESH_TTL)));
        when(members.findById(42L)).thenReturn(Optional.empty());
        assertError(CommonErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(sessions);
    }

    @ParameterizedTest
    @CsvSource({"WITHDRAWN, ACCOUNT_WITHDRAWN", "SUSPENDED, ACCOUNT_SUSPENDED", "EXPIRED, SIGNUP_EXPIRED"})
    void 이용할_수_없는_회원은_상태별_오류를_반환한다(MemberStatus status, UserErrorCode expected) {
        mockMember(status, "USER", NOW);
        assertError(expected);
        verifyNoInteractions(sessions);
    }

    @ParameterizedTest
    @CsvSource({"ACTIVE, ONBOARDING", "PENDING, USER"})
    void 회원_상태와_토큰_유형이_다르면_회전하지_않는다(MemberStatus status, String scope) {
        mockMember(status, scope, NOW);
        assertError(CommonErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(sessions);
    }

    @Test
    void 정식_회원은_기존_세션_ID로_15분과_14일_토큰을_발급한다() {
        mockUserTokenRotation();
        when(sessions.rotateRefreshTokenCas(42L, "sid", "old-hash", "USER", "new-hash", USER_TOKENS.refreshTokenExpiresAt()))
            .thenReturn(1L);
        assertThat(service.refresh(REQUEST).tokens()).isEqualTo(USER_TOKENS);
    }

    @ParameterizedTest
    @CsvSource({"600, 600", "3600, 900", "1, 1"})
    void 가입_대기_토큰은_가입_만료_시각을_넘지_않는다(long remainingSeconds, long accessSeconds) {
        Instant expiry = NOW.plusSeconds(remainingSeconds);
        Instant accessExpiry = NOW.plusSeconds(accessSeconds);
        mockMember(MemberStatus.PENDING, "ONBOARDING", expiry.minus(Duration.ofDays(7)));
        TokenPair tokens = new TokenPair("new-at", accessExpiry, "new-rt", expiry);
        when(issuer.issueOnboardingTokens(42L, "sid", NOW, accessExpiry, expiry)).thenReturn(tokens);
        mockHashes();
        when(sessions.rotateRefreshTokenCas(42L, "sid", "old-hash", "ONBOARDING", "new-hash", expiry)).thenReturn(1L);
        assertThat(service.refresh(REQUEST).tokens()).isEqualTo(tokens);
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0, 999})
    void 가입_기한이_지났거나_1초_미만이면_회전하지_않는다(long remainingMillis) {
        mockMember(MemberStatus.PENDING, "ONBOARDING", NOW.minus(Duration.ofDays(7)).plusMillis(remainingMillis));
        assertError(UserErrorCode.SIGNUP_EXPIRED);
        verifyNoInteractions(sessions);
    }

    @Test
    void 서명_후_저장_직전에_가입_기한에_도달하면_회전하지_않는다() {
        Instant expiry = NOW.plusSeconds(2);
        service = new TokenRefreshService(issuer, members, sessions, advancingClock);
        when(advancingClock.instant()).thenReturn(NOW, expiry);
        when(issuer.verifyRefreshToken("old-rt"))
            .thenReturn(new VerifiedRefreshToken(42L, "sid", "ONBOARDING", expiry.plusSeconds(5)));
        when(members.findById(42L))
            .thenReturn(Optional.of(Member.builder().sttsCd(MemberStatus.PENDING).crtDt(expiry.minus(Duration.ofDays(7))).build()));
        when(issuer.issueOnboardingTokens(42L, "sid", NOW, expiry, expiry))
            .thenReturn(new TokenPair("new-at", expiry, "new-rt", expiry));
        mockHashes();
        assertError(UserErrorCode.SIGNUP_EXPIRED);
        verifyNoInteractions(sessions);
    }

    @Test
    void 저장_직전에_기존_리프레시_토큰이_만료되면_401을_반환하고_회전하지_않는다() {
        Instant oldExpiry = NOW.plusSeconds(1);
        service = new TokenRefreshService(issuer, members, sessions, advancingClock);
        when(advancingClock.instant()).thenReturn(NOW, oldExpiry);
        when(issuer.verifyRefreshToken("old-rt"))
            .thenReturn(new VerifiedRefreshToken(42L, "sid", "USER", oldExpiry));
        when(members.findById(42L))
            .thenReturn(Optional.of(Member.builder().sttsCd(MemberStatus.ACTIVE).crtDt(NOW).build()));
        when(issuer.issueUserTokens(42L, "sid", NOW, ACCESS_TTL, USER_REFRESH_TTL)).thenReturn(USER_TOKENS);
        mockHashes();
        assertError(CommonErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(sessions);
    }

    @ParameterizedTest
    @CsvSource({"0, UNAUTHENTICATED", "-1, UNAUTHENTICATED", "-2, SESSION_REPLACED", "-3, UNAUTHENTICATED"})
    void 회전_결과를_오류_코드에_매핑한다(long result, CommonErrorCode expected) {
        mockUserTokenRotation();
        when(sessions.rotateRefreshTokenCas(42L, "sid", "old-hash", "USER", "new-hash", USER_TOKENS.refreshTokenExpiresAt()))
            .thenReturn(result);
        assertError(expected);
    }

    @Test
    void Valkey_연결_실패는_503으로_변환한다() {
        mockUserTokenRotation();
        when(sessions.rotateRefreshTokenCas(42L, "sid", "old-hash", "USER", "new-hash", USER_TOKENS.refreshTokenExpiresAt()))
            .thenThrow(new RedisConnectionFailureException("연결 실패"));
        assertError(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    private void mockMember(MemberStatus status, String scope, Instant createdAt) {
        when(issuer.verifyRefreshToken("old-rt"))
            .thenReturn(new VerifiedRefreshToken(42L, "sid", scope, NOW.plus(USER_REFRESH_TTL)));
        when(members.findById(42L)).thenReturn(Optional.of(Member.builder().sttsCd(status).crtDt(createdAt).build()));
    }

    private void mockUserTokenRotation() {
        mockMember(MemberStatus.ACTIVE, "USER", NOW);
        when(issuer.issueUserTokens(42L, "sid", NOW, ACCESS_TTL, USER_REFRESH_TTL)).thenReturn(USER_TOKENS);
        mockHashes();
    }

    private void mockHashes() {
        when(issuer.hashRefreshToken("old-rt")).thenReturn("old-hash");
        when(issuer.hashRefreshToken("new-rt")).thenReturn("new-hash");
    }

    private void assertError(ErrorCode expected) {
        assertThatExceptionOfType(BusinessException.class)
            .isThrownBy(() -> service.refresh(REQUEST))
            .satisfies(error -> assertThat(error.getErrorCode()).isEqualTo(expected));
    }
}
