package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.LoginResponse;
import com.br.user.dto.TokenPair;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.event.SessionReplacedEventPublisher;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.MemberSessionRepository.SessionSnapshot;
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
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("공통 로그인 세션 발급 파이프라인(LoginSessionService) 단위 테스트")
class LoginSessionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-23T01:00:00Z");

    @Mock
    private MemberRepository memberRepository;
    @Mock
    private MemberSessionRepository memberSessionRepository;
    @Mock
    private LoginPersistenceService loginPersistenceService;
    @Mock
    private JwtTokenIssuer jwtTokenIssuer;
    @Mock
    private SessionReplacedEventPublisher sessionReplacedEventPublisher;

    private LoginSessionService service;

    @BeforeEach
    void setUp() {
        service = new LoginSessionService(
            memberRepository,
            memberSessionRepository,
            loginPersistenceService,
            jwtTokenIssuer,
            sessionReplacedEventPublisher,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void ACTIVE_회원이_다른_기기에서_로그인하면_세션을_교체하고_EVT12를_발행한다() {
        Member member = buildMember(10L, MemberStatus.ACTIVE, NOW.minus(Duration.ofDays(3)));
        TokenPair tokens = new TokenPair("at", NOW.plus(Duration.ofMinutes(15)), "rt", NOW.plus(Duration.ofDays(14)));

        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), any())).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(member));
        when(jwtTokenIssuer.issueUserTokens(eq(10L), anyString(), eq(NOW), eq(Duration.ofMinutes(15)), eq(Duration.ofDays(14))))
            .thenReturn(tokens);
        when(jwtTokenIssuer.hashRefreshToken("rt")).thenReturn("rt-hash");
        when(memberSessionRepository.findSession(10L))
            .thenReturn(Optional.of(new SessionSnapshot("sid-old", "USER", "device-A")));
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(10L), anyString())).thenReturn(true);
        when(memberSessionRepository.replaceSessionCas(
            eq(10L), eq("sid-old"), anyString(), eq("rt-hash"), eq("USER"), eq("device-B"), eq(tokens.refreshTokenExpiresAt()), eq(NOW)
        )).thenReturn(1L);

        LoginResponse response = service.issueSession(10L, 99L, "device-B", true);

        assertThat(response.status()).isEqualTo("ACTIVE");
        assertThat(response.nextStep()).isEqualTo("NONE");
        assertThat(response.replacedOtherDevice()).isTrue();
        assertThat(response.tokens()).isEqualTo(tokens);
        verify(loginPersistenceService).recordLastLogin(99L, NOW);
        verify(sessionReplacedEventPublisher).publishSessionReplaced(
            eq(10L), eq("sid-old"), anyString(), eq("device-A"), eq("device-B"), eq(NOW)
        );
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @Test
    void 같은_기기에서_재로그인하면_replacedOtherDevice는_false이고_EVT12를_발행하지_않는다() {
        Member member = buildMember(10L, MemberStatus.ACTIVE, NOW.minus(Duration.ofDays(1)));
        TokenPair tokens = new TokenPair("at", NOW.plus(Duration.ofMinutes(15)), "rt", NOW.plus(Duration.ofDays(14)));

        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), any())).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(member));
        when(jwtTokenIssuer.issueUserTokens(eq(10L), anyString(), eq(NOW), any(), any())).thenReturn(tokens);
        when(jwtTokenIssuer.hashRefreshToken("rt")).thenReturn("rt-hash");
        when(memberSessionRepository.findSession(10L))
            .thenReturn(Optional.of(new SessionSnapshot("sid-old", "USER", "device-A")));
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(10L), anyString())).thenReturn(true);
        when(memberSessionRepository.replaceSessionCas(
            eq(10L), eq("sid-old"), anyString(), eq("rt-hash"), eq("USER"), eq("device-A"), eq(tokens.refreshTokenExpiresAt()), eq(NOW)
        )).thenReturn(1L);

        LoginResponse response = service.issueSession(10L, 99L, "device-A", true);

        assertThat(response.replacedOtherDevice()).isFalse();
        verify(sessionReplacedEventPublisher, never()).publishSessionReplaced(any(), any(), any(), any(), any(), any());
    }

    @Test
    void 기존_세션에_deviceId가_없으면_replacedOtherDevice는_false로_폴백한다() {
        assertThat(LoginSessionService.isOtherDeviceReplacement(true, "", "device-B")).isFalse();
        assertThat(LoginSessionService.isOtherDeviceReplacement(true, "device-A", "")).isFalse();
        assertThat(LoginSessionService.isOtherDeviceReplacement(false, "device-A", "device-B")).isFalse();
        assertThat(LoginSessionService.isOtherDeviceReplacement(true, "device-A", "device-B")).isTrue();
    }

    @Test
    void PENDING_7일_이내_회원은_ONBOARDING_토큰과_ACCOUNT_단계를_반환하며_다른_기기_교체시_true다() {
        Instant createdAt = NOW.minus(Duration.ofDays(2));
        Instant pendingExpiresAt = createdAt.plus(Duration.ofDays(7));
        Member member = buildMember(10L, MemberStatus.PENDING, createdAt);
        TokenPair tokens = new TokenPair("onb-at", NOW.plus(Duration.ofMinutes(15)), "onb-rt", pendingExpiresAt);

        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), any())).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(member));
        when(jwtTokenIssuer.issueOnboardingTokens(eq(10L), anyString(), eq(NOW), eq(NOW.plus(Duration.ofMinutes(15))), eq(pendingExpiresAt)))
            .thenReturn(tokens);
        when(jwtTokenIssuer.hashRefreshToken("onb-rt")).thenReturn("onb-rt-hash");
        when(memberSessionRepository.findSession(10L))
            .thenReturn(Optional.of(new SessionSnapshot("sid-onb-old", "ONBOARDING", "device-A")));
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(10L), anyString())).thenReturn(true);
        when(memberSessionRepository.replaceSessionCas(
            eq(10L), eq("sid-onb-old"), anyString(), eq("onb-rt-hash"), eq("ONBOARDING"), eq("device-B"), eq(pendingExpiresAt), eq(NOW)
        )).thenReturn(1L);

        LoginResponse response = service.issueSession(10L, 99L, "device-B", true);

        assertThat(response.status()).isEqualTo("PENDING");
        assertThat(response.nextStep()).isEqualTo("ACCOUNT");
        assertThat(response.replacedOtherDevice()).isTrue();
        verify(sessionReplacedEventPublisher).publishSessionReplaced(
            eq(10L), eq("sid-onb-old"), anyString(), eq("device-A"), eq("device-B"), eq(NOW)
        );
    }

    @Test
    void 카카오_로그인처럼_allowPending이_false면_PENDING_회원은_403_FORBIDDEN으로_차단한다() {
        Member member = buildMember(10L, MemberStatus.PENDING, NOW.minus(Duration.ofDays(1)));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), any())).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(member));

        assertThatThrownBy(() -> service.issueSession(10L, 99L, "device-A", false))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.FORBIDDEN);

        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @Test
    void PENDING_7일_초과_회원은_조건부_EXPIRED_전환_후_410_SIGNUP_EXPIRED를_던진다() {
        Member member = buildMember(10L, MemberStatus.PENDING, NOW.minus(Duration.ofDays(8)));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), any())).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(member));
        when(loginPersistenceService.expirePendingMember(10L, NOW.minus(Duration.ofDays(7)), NOW)).thenReturn(true);

        assertThatThrownBy(() -> service.issueSession(10L, 99L, "device-A", true))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.SIGNUP_EXPIRED);

        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @Test
    void WITHDRAWN과_SUSPENDED_회원은_각각_403_오류코드를_반환한다() {
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), any())).thenReturn(true);
        when(memberRepository.findById(10L))
            .thenReturn(Optional.of(buildMember(10L, MemberStatus.WITHDRAWN, NOW.minus(Duration.ofDays(10)))))
            .thenReturn(Optional.of(buildMember(10L, MemberStatus.SUSPENDED, NOW.minus(Duration.ofDays(10)))));

        assertThatThrownBy(() -> service.issueSession(10L, 99L, "device-A", true))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.ACCOUNT_WITHDRAWN);

        assertThatThrownBy(() -> service.issueSession(10L, 99L, "device-A", true))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.ACCOUNT_SUSPENDED);
    }

    @Test
    void Valkey_CAS_교체_실패시_503을_던지고_EVT12를_발행하지_않는다() {
        Member member = buildMember(10L, MemberStatus.ACTIVE, NOW.minus(Duration.ofDays(1)));
        TokenPair tokens = new TokenPair("at", NOW.plus(Duration.ofMinutes(15)), "rt", NOW.plus(Duration.ofDays(14)));

        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), any())).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(member));
        when(jwtTokenIssuer.issueUserTokens(eq(10L), anyString(), eq(NOW), any(), any())).thenReturn(tokens);
        when(jwtTokenIssuer.hashRefreshToken("rt")).thenReturn("rt-hash");
        when(memberSessionRepository.findSession(10L))
            .thenReturn(Optional.of(new SessionSnapshot("sid-old", "USER", "device-A")));
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(10L), anyString())).thenReturn(true);
        when(memberSessionRepository.replaceSessionCas(
            eq(10L), eq("sid-old"), anyString(), eq("rt-hash"), eq("USER"), eq("device-B"), eq(tokens.refreshTokenExpiresAt()), eq(NOW)
        )).thenReturn(0L);

        assertThatThrownBy(() -> service.issueSession(10L, 99L, "device-B", true))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        verify(loginPersistenceService, never()).recordLastLogin(any(), any());
        verify(sessionReplacedEventPublisher, never()).publishSessionReplaced(any(), any(), any(), any(), any(), any());
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @Test
    void PENDING_만료_1초_미만_임박_구간은_503이_아닌_410_SIGNUP_EXPIRED를_반환한다() {
        Member member = buildMember(10L, MemberStatus.PENDING, NOW.minus(Duration.ofDays(7)).plusMillis(500));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), any())).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(member));

        assertThatThrownBy(() -> service.issueSession(10L, 99L, "device-A", true))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.SIGNUP_EXPIRED);

        verify(loginPersistenceService, never()).expirePendingMember(any(), any(), any());
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @Test
    void 저장_직전_시각이_PENDING_만료에_도달하면_500이_아닌_410_SIGNUP_EXPIRED를_던지고_락을_해제한다() {
        Instant initialNow = NOW;
        Instant createdAt = initialNow.minus(Duration.ofDays(7)).plusSeconds(2);
        Instant pendingExpiresAt = createdAt.plus(Duration.ofDays(7));
        Member member = buildMember(10L, MemberStatus.PENDING, createdAt);
        TokenPair tokens = new TokenPair("onb-at", pendingExpiresAt, "onb-rt", pendingExpiresAt);

        Clock advancingClock = new Clock() {
            private int calls = 0;

            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return calls++ == 0 ? initialNow : initialNow.plusSeconds(2);
            }
        };

        LoginSessionService advancingService = new LoginSessionService(
            memberRepository,
            memberSessionRepository,
            loginPersistenceService,
            jwtTokenIssuer,
            sessionReplacedEventPublisher,
            advancingClock
        );

        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), any())).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(member));
        when(jwtTokenIssuer.issueOnboardingTokens(eq(10L), anyString(), eq(initialNow), eq(pendingExpiresAt), eq(pendingExpiresAt)))
            .thenReturn(tokens);
        when(jwtTokenIssuer.hashRefreshToken("onb-rt")).thenReturn("onb-rt-hash");
        when(memberSessionRepository.findSession(10L)).thenReturn(Optional.empty());
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(10L), anyString())).thenReturn(true);

        assertThatThrownBy(() -> advancingService.issueSession(10L, 99L, "device-A", true))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.SIGNUP_EXPIRED);

        verify(memberSessionRepository, never()).replaceSessionCas(any(), any(), any(), any(), any(), any(), any(), any());
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    private static Member buildMember(Long sn, MemberStatus status, Instant createdAt) {
        Member member = Member.builder()
            .rlnm("홍길동")
            .sttsCd(status)
            .crtDt(createdAt)
            .mdfcnDt(createdAt)
            .build();
        ReflectionTestUtils.setField(member, "sn", sn);
        return member;
    }
}
