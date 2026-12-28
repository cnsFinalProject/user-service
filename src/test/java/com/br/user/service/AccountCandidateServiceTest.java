package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.TradeAccountCandidate;
import com.br.user.client.TradeAccountClient;
import com.br.user.dto.AccountCandidatesResponse;
import com.br.user.entity.Member;
import com.br.user.entity.MemberBankAccount;
import com.br.user.entity.MemberBankAccountStatus;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberBankAccountRepository;
import com.br.user.repository.MemberRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("API-USR-06 주계좌 후보 조회 서비스 단위 테스트")
class AccountCandidateServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-22T06:00:00Z");

    @Mock
    private MemberRepository memberRepository;

    @Mock
    private MemberBankAccountRepository memberBankAccountRepository;

    @Mock
    private TradeAccountClient tradeAccountClient;

    private AccountCandidateService service;

    @BeforeEach
    void setUp() {
        service = new AccountCandidateService(
            memberRepository,
            memberBankAccountRepository,
            tradeAccountClient,
            Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void 유효한_PENDING_회원이_SIGNUP_목적으로_조회하면_계좌_후보_목록을_반환한다() {
        Member pending = member(10L, MemberStatus.PENDING, FIXED_NOW.minus(Duration.ofDays(2)));
        when(memberRepository.findById(10L)).thenReturn(Optional.of(pending));
        when(tradeAccountClient.listAccountCandidates(10L)).thenReturn(List.of(
            new TradeAccountCandidate("acct_ref_1", "901", "모의은행 A", "모의은행 A 입출금", "901-***-***123", "홍길동", "199000000000000000000001")
        ));

        AccountCandidatesResponse response = service.listCandidates("10", "SIGNUP");

        assertThat(response.items()).hasSize(1);
        assertThat(response.items().get(0).accountRef()).isEqualTo("acct_ref_1");
        assertThat(response.items().get(0).bankCode()).isEqualTo("901");
        assertThat(response.items().get(0).maskedNumber()).isEqualTo("901-***-***123");
        verify(tradeAccountClient).listAccountCandidates(10L);
    }

    @Test
    void ACTIVE_회원이_CHANGE_목적으로_조회하면_계좌_후보_목록을_반환한다() {
        Member active = member(20L, MemberStatus.ACTIVE, FIXED_NOW.minus(Duration.ofDays(30)));
        when(memberRepository.findById(20L)).thenReturn(Optional.of(active));
        when(tradeAccountClient.listAccountCandidates(20L)).thenReturn(List.of(
            new TradeAccountCandidate("acct_ref_2", "902", "모의은행 B", "모의은행 B 자유입출금", "902-***-***456", "홍길동", "199000000000000000000002")
        ));

        AccountCandidatesResponse response = service.listCandidates("20", "CHANGE");

        assertThat(response.items()).hasSize(1);
        assertThat(response.items().get(0).accountRef()).isEqualTo("acct_ref_2");
    }

    @Test
    void trade가_빈_목록을_반환하면_오류_없이_빈_items를_반환한다() {
        Member pending = member(15L, MemberStatus.PENDING, FIXED_NOW.minus(Duration.ofDays(1)));
        when(memberRepository.findById(15L)).thenReturn(Optional.of(pending));
        when(tradeAccountClient.listAccountCandidates(15L)).thenReturn(List.of());

        AccountCandidatesResponse response = service.listCandidates("15", "SIGNUP");

        assertThat(response.items()).isEmpty();
    }

    @Test
    void 기한이_7일_지난_PENDING_회원은_410_SIGNUP_EXPIRED를_반환한다() {
        Member expiredPending = member(11L, MemberStatus.PENDING, FIXED_NOW.minus(Duration.ofDays(8)));
        when(memberRepository.findById(11L)).thenReturn(Optional.of(expiredPending));

        assertThatThrownBy(() -> service.listCandidates("11", "SIGNUP"))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.SIGNUP_EXPIRED);
        verifyNoInteractions(tradeAccountClient);
    }

    @Test
    void EXPIRED_회원은_410_SIGNUP_EXPIRED를_반환한다() {
        Member expired = member(12L, MemberStatus.EXPIRED, FIXED_NOW.minus(Duration.ofDays(10)));
        when(memberRepository.findById(12L)).thenReturn(Optional.of(expired));

        assertThatThrownBy(() -> service.listCandidates("12", "SIGNUP"))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.SIGNUP_EXPIRED);
        verifyNoInteractions(tradeAccountClient);
    }

    @Test
    void ACTIVE_회원이_SIGNUP_목적으로_조회하면_403_FORBIDDEN을_반환한다() {
        Member active = member(21L, MemberStatus.ACTIVE, FIXED_NOW.minus(Duration.ofDays(10)));
        when(memberRepository.findById(21L)).thenReturn(Optional.of(active));

        assertThatThrownBy(() -> service.listCandidates("21", "SIGNUP"))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.FORBIDDEN);
        verifyNoInteractions(tradeAccountClient);
    }

    @Test
    void PENDING_회원이_CHANGE_목적으로_조회하면_403_ONBOARDING_INCOMPLETE와_nextStep을_반환한다() {
        Member pending = member(13L, MemberStatus.PENDING, FIXED_NOW.minus(Duration.ofDays(1)));
        when(memberRepository.findById(13L)).thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> service.listCandidates("13", "CHANGE"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                BusinessException be = (BusinessException) ex;
                assertThat(be.getErrorCode()).isEqualTo(CommonErrorCode.ONBOARDING_INCOMPLETE);
                assertThat(be.getDetails()).containsEntry("nextStep", "ACCOUNT");
            });
        verifyNoInteractions(tradeAccountClient);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "abc", "0", "-5"})
    void X_User_Id가_없거나_잘못되면_401_UNAUTHENTICATED를_반환한다(String invalidUserId) {
        assertThatThrownBy(() -> service.listCandidates(invalidUserId, "SIGNUP"))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(memberRepository, tradeAccountClient);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "INVALID", "signup"})
    void purpose가_누락되거나_허용되지_않은_값이면_400_VALIDATION_FAILED를_반환한다(String invalidPurpose) {
        assertThatThrownBy(() -> service.listCandidates("10", invalidPurpose))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(memberRepository, tradeAccountClient);
    }

    @Test
    void 존재하지_않는_회원이면_401_UNAUTHENTICATED를_반환한다() {
        when(memberRepository.findById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.listCandidates("999", "SIGNUP"))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(tradeAccountClient);
    }

    @Test
    void 가입_후보에서_타인_명의를_제외하고_공백만_다른_예금주는_허용한다() {
        when(memberRepository.findById(10L)).thenReturn(Optional.of(member(10L, MemberStatus.PENDING, FIXED_NOW)));
        when(tradeAccountClient.listAccountCandidates(10L)).thenReturn(List.of(
            new TradeAccountCandidate("other", "901", null, null, "901-***-***123", "김길동", "1".repeat(24)),
            new TradeAccountCandidate("mine", "901", null, null, "901-***-***456", " 홍 길동 ", "2".repeat(24))
        ));

        assertThat(service.listCandidates("10", "SIGNUP").items())
            .extracting(c -> c.accountRef()).containsExactly("mine");
        verifyNoInteractions(memberBankAccountRepository);
    }

    @Test
    void 변경_후보에서_현재_대표계좌와_핀테크이용번호가_같은_계좌만_제외한다() {
        when(memberRepository.findById(20L)).thenReturn(Optional.of(member(20L, MemberStatus.ACTIVE, FIXED_NOW)));
        when(memberBankAccountRepository.findByMbrSnAndRprsYnTrueAndSttsCd(20L, MemberBankAccountStatus.ACTIVE))
            .thenReturn(Optional.of(MemberBankAccount.builder().fntcUtztnNo("1".repeat(24)).build()));
        when(tradeAccountClient.listAccountCandidates(20L)).thenReturn(List.of(
            new TradeAccountCandidate("current", "901", null, null, "901-***-***123", "홍길동", "1".repeat(24)),
            new TradeAccountCandidate("next", "901", null, null, "901-***-***123", "홍길동", "2".repeat(24))
        ));

        assertThat(service.listCandidates("20", "CHANGE").items())
            .extracting(c -> c.accountRef()).containsExactly("next");
    }

    private static Member member(Long sn, MemberStatus status, Instant createdAt) {
        Member member = Member.builder()
            .rlnm("홍길동")
            .sttsCd(status)
            .crtDt(createdAt)
            .build();
        ReflectionTestUtils.setField(member, "sn", sn);
        return member;
    }
}
