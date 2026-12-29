package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberRepository.PendingExpirationTarget;
import com.br.user.repository.MemberSessionRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.Limit;

@ExtendWith(MockitoExtension.class)
class PendingMemberExpirationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");
    private static final Instant CUTOFF = NOW.minus(Duration.ofDays(7));
    private static final Instant OLDER = CUTOFF.minusMillis(1);

    @Mock
    private MemberRepository members;
    @Mock
    private MemberCredentialRepository credentials;
    @Mock
    private MemberSessionRepository sessions;

    private PendingMemberExpirationService service;

    @BeforeEach
    void setUp() {
        var persistence = new PendingMemberExpirationPersistenceService(
            new LoginPersistenceService(members, credentials)
        );
        service = new PendingMemberExpirationService(
            members, persistence, sessions, Clock.fixed(NOW, ZoneOffset.UTC), 2, 2
        );
    }

    @Test
    void 동일한_7일_기준으로_생성시각과_회원번호_순서에_따라_다음_청크를_처리한다() {
        when(members.findPendingExpirationTargets(CUTOFF, null, null, Limit.of(2)))
            .thenReturn(List.of(new Target(9L, OLDER), new Target(1L, CUTOFF)));
        when(members.findPendingExpirationTargets(CUTOFF, CUTOFF, 1L, Limit.of(2)))
            .thenReturn(List.of(new Target(2L, CUTOFF)));
        for (long sn : List.of(9L, 1L, 2L)) {
            when(members.expirePendingIfEligible(sn, CUTOFF, NOW)).thenReturn(1);
        }

        assertThat(service.expirePendingMembers()).isEqualTo(3);

        var order = inOrder(members, credentials, sessions);
        for (long sn : List.of(9L, 1L, 2L)) {
            order.verify(members).expirePendingIfEligible(sn, CUTOFF, NOW);
            order.verify(credentials).deleteByMbrSn(sn);
            order.verify(credentials).flush();
            order.verify(sessions).deleteSession(sn);
        }
    }

    @Test
    void 동시_가입_완료로_갱신된_행이_없으면_인증수단과_세션을_유지한다() {
        when(members.findPendingExpirationTargets(CUTOFF, null, null, Limit.of(2)))
            .thenReturn(List.of(new Target(1L, CUTOFF)));
        when(members.expirePendingIfEligible(1L, CUTOFF, NOW)).thenReturn(0);

        assertThat(service.expirePendingMembers()).isZero();
        verifyNoInteractions(credentials, sessions);
    }

    @Test
    void 개별_실패가_발생해도_나머지_회원을_처리하고_실패한_회원은_다음_실행에서_재시도한다() {
        when(members.findPendingExpirationTargets(CUTOFF, null, null, Limit.of(2)))
            .thenReturn(List.of(new Target(1L, OLDER), new Target(2L, CUTOFF)))
            .thenReturn(List.of(new Target(2L, CUTOFF)));
        when(members.findPendingExpirationTargets(CUTOFF, CUTOFF, 2L, Limit.of(2)))
            .thenReturn(List.of(new Target(3L, CUTOFF)));
        when(members.expirePendingIfEligible(1L, CUTOFF, NOW)).thenReturn(1);
        when(members.expirePendingIfEligible(2L, CUTOFF, NOW))
            .thenThrow(new DataAccessResourceFailureException("저장 실패")).thenReturn(1);
        when(members.expirePendingIfEligible(3L, CUTOFF, NOW)).thenReturn(1);

        assertThat(service.expirePendingMembers()).isEqualTo(2);
        verify(members).expirePendingIfEligible(2L, CUTOFF, NOW);
        verify(sessions, never()).deleteSession(2L);
        verify(sessions).deleteSession(3L);

        assertThat(service.expirePendingMembers()).isOne();
        verify(sessions).deleteSession(2L);
    }

    @Test
    void 세션_삭제_실패도_만료_건수에_포함하고_다음_회원을_처리한다() {
        when(members.findPendingExpirationTargets(CUTOFF, null, null, Limit.of(2)))
            .thenReturn(List.of(new Target(1L, OLDER), new Target(2L, CUTOFF)));
        when(members.expirePendingIfEligible(1L, CUTOFF, NOW)).thenReturn(1);
        when(members.expirePendingIfEligible(2L, CUTOFF, NOW)).thenReturn(1);
        when(sessions.deleteSession(1L)).thenThrow(new DataAccessResourceFailureException("세션 삭제 실패"));

        assertThat(service.expirePendingMembers()).isEqualTo(2);
        verify(sessions).deleteSession(2L);
    }

    @Test
    void 모든_청크가_가득_차도_실행당_두_청크까지만_조회한다() {
        when(members.findPendingExpirationTargets(CUTOFF, null, null, Limit.of(2)))
            .thenReturn(List.of(new Target(1L, CUTOFF), new Target(2L, CUTOFF)));
        when(members.findPendingExpirationTargets(CUTOFF, CUTOFF, 2L, Limit.of(2)))
            .thenReturn(List.of(new Target(3L, CUTOFF), new Target(4L, CUTOFF)));
        for (long sn = 1; sn <= 4; sn++) {
            when(members.expirePendingIfEligible(sn, CUTOFF, NOW)).thenReturn(1);
        }

        assertThat(service.expirePendingMembers()).isEqualTo(4);
        verifyNoMoreInteractions(members);
    }

    @Test
    void 배치_크기나_최대_반복_횟수가_0_이하면_생성에_실패한다() {
        var persistence = new PendingMemberExpirationPersistenceService(
            new LoginPersistenceService(members, credentials)
        );
        Clock fixed = Clock.fixed(NOW, ZoneOffset.UTC);
        assertThatThrownBy(() -> new PendingMemberExpirationService(members, persistence, sessions, fixed, 0, 2))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PendingMemberExpirationService(members, persistence, sessions, fixed, 2, 0))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private record Target(Long getSn, Instant getCrtDt) implements PendingExpirationTarget {
    }
}
