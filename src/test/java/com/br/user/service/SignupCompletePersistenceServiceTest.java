package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.ResolvedPrimaryAccount;
import com.br.user.entity.Member;
import com.br.user.entity.MemberBankAccount;
import com.br.user.entity.MemberStatus;
import com.br.user.entity.TermsAgreement;
import com.br.user.entity.TermsCode;
import com.br.user.repository.MemberBankAccountRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.TermsAgreementRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("API-USR-08 가입 완료 DB 단일 트랜잭션 확정 단위 테스트")
class SignupCompletePersistenceServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-22T08:00:00Z");
    private static final Duration PENDING_EXPIRATION = Duration.ofDays(7);

    @Mock
    private MemberRepository memberRepository;

    @Mock
    private MemberBankAccountRepository memberBankAccountRepository;

    @Mock
    private TermsAgreementRepository termsAgreementRepository;

    private SignupCompletePersistenceService persistenceService;

    @BeforeEach
    void setUp() {
        persistenceService = new SignupCompletePersistenceService(
            memberRepository,
            memberBankAccountRepository,
            termsAgreementRepository
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void 조건부_ACTIVE_전환_성공시_대표계좌_1건과_오픈뱅킹_약관_2건을_MBR_감사열과_함께_저장한다() {
        when(memberRepository.activatePendingMember(
            eq(10L), eq("$2a$10$pin"), eq(NOW.minus(PENDING_EXPIRATION)), eq(NOW), eq("MBR:10")
        )).thenReturn(1);

        persistenceService.activateMemberWithPrimaryAccount(
            10L,
            "$2a$10$pin",
            sampleAccount(),
            new byte[] {1, 2, 3},
            "acct-hash",
            Map.of(
                TermsCode.OPENBANKING_INQUIRY, "2026-12-01",
                TermsCode.OPENBANKING_WITHDRAW, "2026-12-01"
            ),
            NOW,
            PENDING_EXPIRATION
        );

        ArgumentCaptor<MemberBankAccount> accountCaptor = ArgumentCaptor.forClass(MemberBankAccount.class);
        verify(memberBankAccountRepository).saveAndFlush(accountCaptor.capture());
        MemberBankAccount savedAccount = accountCaptor.getValue();
        assertThat(savedAccount.getMbrSn()).isEqualTo(10L);
        assertThat(savedAccount.getBankCd()).isEqualTo("901");
        assertThat(savedAccount.getFntcUtztnNo()).isEqualTo("199000000000000000000001");
        assertThat(savedAccount.isRprsYn()).isTrue();
        assertThat(savedAccount.getFrstRgtrId()).isEqualTo("MBR:10");
        assertThat(savedAccount.getLastMdfrId()).isEqualTo("MBR:10");

        ArgumentCaptor<List<TermsAgreement>> termsCaptor = ArgumentCaptor.forClass(List.class);
        verify(termsAgreementRepository).saveAllAndFlush(termsCaptor.capture());
        assertThat(termsCaptor.getValue()).hasSize(2);
        assertThat(termsCaptor.getValue())
            .allSatisfy(t -> {
                assertThat(t.getFrstRgtrId()).isEqualTo("MBR:10");
                assertThat(t.getLastMdfrId()).isEqualTo("MBR:10");
            });
    }

    @Test
    void 이미_ACTIVE로_전환된_경합_요청이면_401_UNAUTHENTICATED를_던지고_후속_저장을_건너뛴다() {
        Member active = Member.builder().sttsCd(MemberStatus.ACTIVE).crtDt(NOW.minus(Duration.ofDays(1))).build();
        ReflectionTestUtils.setField(active, "sn", 10L);

        when(memberRepository.activatePendingMember(any(), any(), any(), any(), any())).thenReturn(0);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(active));

        assertThatThrownBy(() -> persistenceService.activateMemberWithPrimaryAccount(
            10L, "$2a$10$pin", sampleAccount(), new byte[] {1}, "acct-hash",
            Map.of(TermsCode.OPENBANKING_INQUIRY, "2026-12-01"), NOW, PENDING_EXPIRATION
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UNAUTHENTICATED);

        verifyNoInteractions(memberBankAccountRepository, termsAgreementRepository);
    }

    @Test
    void 기한이_지난_PENDING이면_410_SIGNUP_EXPIRED를_던지고_후속_저장을_건너뛴다() {
        Member expiredPending = Member.builder().sttsCd(MemberStatus.PENDING).crtDt(NOW.minus(Duration.ofDays(8))).build();
        ReflectionTestUtils.setField(expiredPending, "sn", 10L);

        when(memberRepository.activatePendingMember(any(), any(), any(), any(), any())).thenReturn(0);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(expiredPending));

        assertThatThrownBy(() -> persistenceService.activateMemberWithPrimaryAccount(
            10L, "$2a$10$pin", sampleAccount(), new byte[] {1}, "acct-hash",
            Map.of(TermsCode.OPENBANKING_INQUIRY, "2026-12-01"), NOW, PENDING_EXPIRATION
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.SIGNUP_EXPIRED);

        verifyNoInteractions(memberBankAccountRepository, termsAgreementRepository);
    }

    private static ResolvedPrimaryAccount sampleAccount() {
        return new ResolvedPrimaryAccount(
            "acct_ref_mock_901_001",
            "901",
            "모의은행 A",
            "모의은행 A 입출금",
            "901-***-***123",
            "홍길동",
            "199000000000000000000001",
            "9011234567890",
            NOW
        );
    }
}
