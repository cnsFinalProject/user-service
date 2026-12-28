package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.event.PinLockedEventPublisher;
import com.br.user.repository.MemberRepository;
import com.br.user.service.PinApprovalPersistenceService.PinVerificationOutcome;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PinApprovalPersistenceServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-28T00:00:00Z");
    private final MemberRepository members = mock(MemberRepository.class);
    private final PinLockedEventPublisher publisher = mock(PinLockedEventPublisher.class);
    private final PinApprovalPersistenceService service = new PinApprovalPersistenceService(members, publisher);

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4})
    void 네_번째까지는_실패_횟수만_기록한다(int attempt) {
        prepareMember(attempt - 1, null);
        when(members.recordPinFailureIfMatches(42L, "hash", attempt - 1, attempt, null, NOW)).thenReturn(1);

        assertThat(service.recordVerificationOutcome(42L, "hash", false, NOW))
            .isEqualTo(PinVerificationOutcome.mismatch(5 - attempt));
        verifyNoInteractions(publisher);
    }

    @Test
    void 다섯_번째_실패로_잠기면_한_번_발행한다() {
        prepareMember(4, null);
        when(members.recordPinFailureIfMatches(42L, "hash", 4, 5, NOW, NOW)).thenReturn(1);

        assertThat(service.recordVerificationOutcome(42L, "hash", false, NOW))
            .isEqualTo(PinVerificationOutcome.locked());
        verify(publisher).publishPinLocked(42L, NOW);
        verifyNoMoreInteractions(publisher);
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 5})
    void 잠금_시각이_있거나_실패_횟수가_한도에_도달하면_재발행하지_않는다(int failures) {
        prepareMember(failures, failures == 4 ? NOW : null);

        assertThat(service.recordVerificationOutcome(42L, "hash", false, NOW))
            .isEqualTo(PinVerificationOutcome.locked());
        verify(members).findByIdForUpdate(42L);
        verifyNoMoreInteractions(members);
        verifyNoInteractions(publisher);
    }

    @Test
    void PIN_변경_경합으로_잠금_갱신에_실패하면_발행하지_않는다() {
        prepareMember(4, null);
        when(members.recordPinFailureIfMatches(42L, "hash", 4, 5, NOW, NOW)).thenReturn(0);

        assertThat(service.recordVerificationOutcome(42L, "hash", false, NOW))
            .isEqualTo(PinVerificationOutcome.pinChanged());
        verify(members).recordPinFailureIfMatches(42L, "hash", 4, 5, NOW, NOW);
        verifyNoInteractions(publisher);
    }

    @Test
    void 검증에_성공하면_실패_횟수를_초기화하고_발행하지_않는다() {
        prepareMember(4, null);
        when(members.resetPinFailCountIfMatches(42L, "hash", NOW)).thenReturn(1);

        assertThat(service.recordVerificationOutcome(42L, "hash", true, NOW))
            .isEqualTo(PinVerificationOutcome.success());
        verify(members).resetPinFailCountIfMatches(42L, "hash", NOW);
        verifyNoInteractions(publisher);
    }

    private void prepareMember(int failures, Instant lockedAt) {
        Member member = mock(Member.class);
        when(member.getSttsCd()).thenReturn(MemberStatus.ACTIVE);
        when(member.getPinHash()).thenReturn("hash");
        when(member.getPinFailCnt()).thenReturn(failures);
        when(member.getPinLckDt()).thenReturn(lockedAt);
        when(members.findByIdForUpdate(42L)).thenReturn(Optional.of(member));
    }
}
