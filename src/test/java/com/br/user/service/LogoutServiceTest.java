package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.event.UserLoggedOutEventPublisher;
import com.br.user.repository.MemberSessionRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;

@ExtendWith(MockitoExtension.class)
@DisplayName("API-USR-13 로그아웃 서비스 단위 테스트")
class LogoutServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-23T01:00:00Z");

    @Mock
    private MemberSessionRepository sessions;
    @Mock
    private UserLoggedOutEventPublisher eventPublisher;

    private LogoutService service;

    @BeforeEach
    void 준비한다() {
        service = new LogoutService(sessions, eventPublisher, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void 세션_ID가_비어_있으면_락을_획득하지_않고_401을_반환한다() {
        assertThatExceptionOfType(BusinessException.class)
            .isThrownBy(() -> service.logout(42L, " ", "device-a"))
            .satisfies(e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UNAUTHENTICATED));
        verifyNoInteractions(sessions, eventPublisher);
    }

    @Test
    void 생애주기_락을_획득하고_현재_세션이_삭제되면_락을_해제하고_이벤트를_발행한다() {
        when(sessions.acquireMemberLifecycleLock(eq(42L), anyString(), eq(Duration.ofSeconds(15)))).thenReturn(true);
        when(sessions.deleteSessionIfSidMatches(42L, "sid-a")).thenReturn(true);

        service.logout(42L, "sid-a", "  device-a  ");

        verify(sessions).releaseMemberLifecycleLock(eq(42L), anyString());
        verify(eventPublisher).publishUserLoggedOut(42L, "sid-a", "device-a", NOW);
    }

    @Test
    void 이미_삭제되었거나_다른_기기_세션이면_락을_해제하고_이벤트를_발행하지_않는다() {
        when(sessions.acquireMemberLifecycleLock(eq(42L), anyString(), eq(Duration.ofSeconds(15)))).thenReturn(true);
        when(sessions.deleteSessionIfSidMatches(42L, "sid-old")).thenReturn(false);

        service.logout(42L, "sid-old", "device-a");

        verify(sessions).releaseMemberLifecycleLock(eq(42L), anyString());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void 가입_완료_등으로_생애주기_락이_점유되어_있으면_503을_반환하고_세션을_삭제하지_않는다() {
        when(sessions.acquireMemberLifecycleLock(eq(42L), anyString(), eq(Duration.ofSeconds(15)))).thenReturn(false);

        assertThatExceptionOfType(BusinessException.class)
            .isThrownBy(() -> service.logout(42L, "sid-a", "device-a"))
            .satisfies(e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void 세션_삭제_중_Valkey_오류가_발생해도_락을_해제하고_503을_반환한다() {
        when(sessions.acquireMemberLifecycleLock(eq(42L), anyString(), eq(Duration.ofSeconds(15)))).thenReturn(true);
        when(sessions.deleteSessionIfSidMatches(42L, "sid-a"))
            .thenThrow(new RedisConnectionFailureException("연결 실패"));

        assertThatExceptionOfType(BusinessException.class)
            .isThrownBy(() -> service.logout(42L, "sid-a", "device-a"))
            .satisfies(e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        verify(sessions).releaseMemberLifecycleLock(eq(42L), anyString());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void 이벤트_발행_예외가_발생해도_로그아웃을_정상_완료한다() {
        when(sessions.acquireMemberLifecycleLock(eq(42L), anyString(), eq(Duration.ofSeconds(15)))).thenReturn(true);
        when(sessions.deleteSessionIfSidMatches(42L, "sid-a")).thenReturn(true);
        doThrow(new RuntimeException("발행 실패"))
            .when(eventPublisher).publishUserLoggedOut(eq(42L), eq("sid-a"), eq("device-a"), any(Instant.class));

        service.logout(42L, "sid-a", "device-a");

        verify(sessions).releaseMemberLifecycleLock(eq(42L), anyString());
    }
}
