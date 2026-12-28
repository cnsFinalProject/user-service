package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.mockito.InOrder;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.ContractClient;
import com.br.user.dto.ActiveContractsResponse;
import com.br.user.dto.ChangePasswordRequest;
import com.br.user.dto.ChangePinRequest;
import com.br.user.dto.MeResponse;
import com.br.user.dto.OpenContractItem;
import com.br.user.dto.PasswordVerificationPurpose;
import com.br.user.dto.PasswordVerificationRequest;
import com.br.user.dto.PasswordVerificationResponse;
import com.br.user.dto.WithdrawMemberRequest;
import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberBankAccount;
import com.br.user.entity.MemberBankAccountStatus;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.LoginFailureRepository;
import com.br.user.repository.MemberBankAccountRepository;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.MemberSessionRepository.SessionSnapshot;
import com.br.user.repository.PasswordVerificationTokenRepository;
import com.br.user.repository.PinApprovalTokenRepository;
import com.br.user.service.AccountRecoveryPersistenceService.ActiveLocalAccount;
import com.br.user.service.PinChangePersistenceService.ActivePinMember;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("WBS 3.2.5 내 정보·비밀번호·PIN·탈퇴 서비스 단위 테스트")
class MeAndAccountManagementServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-26T08:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Mock
    private MemberRepository memberRepository;
    @Mock
    private MemberCredentialRepository memberCredentialRepository;
    @Mock
    private MemberBankAccountRepository memberBankAccountRepository;
    @Mock
    private PiiCryptoService piiCryptoService;
    @Mock
    private LoginFailureRepository loginFailureRepository;
    @Mock
    private PasswordVerificationTokenRepository passwordVerificationTokenRepository;
    @Mock
    private PinApprovalTokenRepository pinApprovalTokenRepository;
    @Mock
    private MemberSessionRepository memberSessionRepository;
    @Mock
    private AccountRecoveryPersistenceService accountRecoveryPersistenceService;
    @Mock
    private PinChangePersistenceService pinChangePersistenceService;
    @Mock
    private MemberWithdrawalPersistenceService withdrawalPersistenceService;
    @Mock
    private ContractClient contractClient;
    @Mock
    private PasswordEncoder passwordEncoder;

    private MeQueryService meQueryService;
    private PasswordVerificationService passwordVerificationService;
    private PasswordChangeService passwordChangeService;
    private PinChangeService pinChangeService;
    private MemberWithdrawalService memberWithdrawalService;

    @BeforeEach
    void setUp() {
        meQueryService = new MeQueryService(
            memberRepository, memberCredentialRepository, memberBankAccountRepository, piiCryptoService, FIXED_CLOCK
        );
        passwordVerificationService = new PasswordVerificationService(
            memberRepository, memberCredentialRepository, loginFailureRepository,
            passwordVerificationTokenRepository, passwordEncoder, FIXED_CLOCK
        );
        passwordChangeService = new PasswordChangeService(
            passwordVerificationTokenRepository, accountRecoveryPersistenceService,
            memberSessionRepository, loginFailureRepository, passwordEncoder, FIXED_CLOCK
        );
        pinChangeService = new PinChangeService(
            pinApprovalTokenRepository, pinChangePersistenceService, memberSessionRepository, passwordEncoder, FIXED_CLOCK
        );
        memberWithdrawalService = new MemberWithdrawalService(
            contractClient, withdrawalPersistenceService, passwordVerificationTokenRepository,
            pinApprovalTokenRepository, memberSessionRepository, FIXED_CLOCK
        );
    }

    // ==================== API-USR-19 ====================

    @ParameterizedTest
    @ValueSource(strings = {"9011234567123", "901-***-***123"})
    void API_USR_19_원문과_마스킹_저장값_모두_같은_주계좌_표시값을_반환한다(String storedNumber) {
        Member member = buildMember(10L, MemberStatus.ACTIVE, NOW.minus(Duration.ofDays(2)));
        ReflectionTestUtils.setField(member, "pinHash", "$2a$pin");
        MemberCredential local = MemberCredential.builder()
            .mbrSn(10L).certTypeCd(CredentialType.LOCAL).lgnId("baro2026").pswdHash("$2a$pw").build();
        MemberBankAccount account = MemberBankAccount.builder()
            .mbrSn(10L).bankCd("901").bacntNoEnc(new byte[]{1, 2}).bacntNoHash("h")
            .dpstrNm("홍길동").fntcUtztnNo("199000000000000000000010").rprsYn(true)
            .sttsCd(MemberBankAccountStatus.ACTIVE).build();
        ReflectionTestUtils.setField(account, "sn", 77L);

        when(memberRepository.findById(10L)).thenReturn(Optional.of(member));
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(10L, CredentialType.LOCAL))
            .thenReturn(Optional.of(local));
        when(memberCredentialRepository.existsByMbrSnAndCertTypeCd(10L, CredentialType.KAKAO)).thenReturn(true);
        when(piiCryptoService.decryptPhone(any())).thenReturn("01012345678");
        when(memberBankAccountRepository.findByMbrSnAndRprsYnTrueAndSttsCd(10L, MemberBankAccountStatus.ACTIVE))
            .thenReturn(Optional.of(account));
        when(piiCryptoService.decryptAccountNumber(any())).thenReturn(storedNumber);

        MeResponse response = meQueryService.getMe(10L);

        assertThat(response.userId()).isEqualTo(10L);
        assertThat(response.loginId()).isEqualTo("baro2026");
        assertThat(response.status()).isEqualTo("ACTIVE");
        assertThat(response.nextStep()).isEqualTo("NONE");
        assertThat(response.phoneMasked()).isEqualTo("010-****-5678");
        assertThat(response.primaryAccount().accountRef()).isEqualTo("acct_77");
        assertThat(response.primaryAccount().bankName()).isEqualTo("모의은행 A");
        assertThat(response.primaryAccount().productName()).isNull();
        assertThat(response.primaryAccount().maskedNumber()).isEqualTo("901-***-***123");
        assertThat(response.pinSet()).isTrue();
        assertThat(response.pinLocked()).isFalse();
        assertThat(response.kakaoLinked()).isTrue();
        assertThat(response.toString()).doesNotContain("홍길동").doesNotContain("010-****-5678");
    }

    @Test
    void API_USR_19_7일_경과_PENDING_회원은_401_UNAUTHENTICATED로_거절한다() {
        Member expiredPending = buildMember(11L, MemberStatus.PENDING, NOW.minus(Duration.ofDays(7)));
        when(memberRepository.findById(11L)).thenReturn(Optional.of(expiredPending));

        assertThatThrownBy(() -> meQueryService.getMe(11L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.UNAUTHENTICATED);
    }

    @Test
    void API_USR_19_SUSPENDED_회원은_403_ACCOUNT_SUSPENDED를_반환한다() {
        Member suspended = buildMember(12L, MemberStatus.SUSPENDED, NOW.minus(Duration.ofDays(1)));
        when(memberRepository.findById(12L)).thenReturn(Optional.of(suspended));

        assertThatThrownBy(() -> meQueryService.getMe(12L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.ACCOUNT_SUSPENDED);
    }

    // ==================== API-USR-24 ====================

    @Test
    void API_USR_24_비밀번호_일치시_실패카운터를_초기화하고_확인_토큰을_발급한다() {
        Member member = buildMember(10L, MemberStatus.ACTIVE, NOW.minus(Duration.ofDays(1)));
        MemberCredential local = MemberCredential.builder()
            .mbrSn(10L).certTypeCd(CredentialType.LOCAL).lgnId("baro2026").pswdHash("$2a$pw").build();

        when(memberRepository.findById(10L)).thenReturn(Optional.of(member));
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(10L, CredentialType.LOCAL))
            .thenReturn(Optional.of(local));
        when(passwordVerificationTokenRepository.currentGeneration(10L)).thenReturn("2");
        when(loginFailureRepository.reserveAttempt("pwdverify:10", 5L, Duration.ofMinutes(15))).thenReturn(1L);
        when(passwordEncoder.matches("ValidPass1!", "$2a$pw")).thenReturn(true);
        when(passwordVerificationTokenRepository.issueIfGenerationMatches(
            10L, PasswordVerificationPurpose.CHANGE_PASSWORD, "2", NOW, Duration.ofMinutes(5)
        )).thenReturn(Optional.of("pvt_issued"));

        PasswordVerificationResponse res = passwordVerificationService.verifyCurrentPassword(
            10L, new PasswordVerificationRequest("ValidPass1!", PasswordVerificationPurpose.CHANGE_PASSWORD)
        );

        assertThat(res.verificationToken()).isEqualTo("pvt_issued");
        verify(loginFailureRepository).clearFailures("pwdverify:10");
    }

    @Test
    void API_USR_24_다섯번째_실패시_429_RATE_LIMITED를_반환한다() {
        Member member = buildMember(10L, MemberStatus.ACTIVE, NOW.minus(Duration.ofDays(1)));
        MemberCredential local = MemberCredential.builder()
            .mbrSn(10L).certTypeCd(CredentialType.LOCAL).lgnId("baro2026").pswdHash("$2a$pw").build();

        when(memberRepository.findById(10L)).thenReturn(Optional.of(member));
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(10L, CredentialType.LOCAL))
            .thenReturn(Optional.of(local));
        when(passwordVerificationTokenRepository.currentGeneration(10L)).thenReturn("0");
        when(loginFailureRepository.reserveAttempt("pwdverify:10", 5L, Duration.ofMinutes(15))).thenReturn(5L);
        when(passwordEncoder.matches("Wrong1!", "$2a$pw")).thenReturn(false);

        assertThatThrownBy(() -> passwordVerificationService.verifyCurrentPassword(
            10L, new PasswordVerificationRequest("Wrong1!", PasswordVerificationPurpose.WITHDRAW)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.RATE_LIMITED);
    }

    // ==================== API-USR-21 ====================

    @Test
    void API_USR_21_이전_SID_요청은_401로_거절하며_현재_세션을_삭제하지_않는다() {
        when(passwordVerificationTokenRepository.isValid(10L, "pvt_1", PasswordVerificationPurpose.CHANGE_PASSWORD, NOW))
            .thenReturn(true);
        when(memberSessionRepository.findSession(10L))
            .thenReturn(Optional.of(new SessionSnapshot("sid-new-device", "USER", "dev-2")));

        assertThatThrownBy(() -> passwordChangeService.changePassword(
            10L, "sid-old-device", new ChangePasswordRequest("pvt_1", "newpass123!", "newpass123!")
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.UNAUTHENTICATED);

        verify(memberSessionRepository, never()).deleteSession(anyLong());
        verify(passwordVerificationTokenRepository, never()).consume(anyLong(), anyString(), any(), any());
    }

    @Test
    void API_USR_21_기존_비밀번호와_같으면_422를_반환하고_토큰을_소비하지_않는다() {
        when(passwordVerificationTokenRepository.isValid(10L, "pvt_1", PasswordVerificationPurpose.CHANGE_PASSWORD, NOW))
            .thenReturn(true);
        when(memberSessionRepository.findSession(10L))
            .thenReturn(Optional.of(new SessionSnapshot("sid-1", "USER", "dev-1")));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), any())).thenReturn(true);
        when(accountRecoveryPersistenceService.findActiveLocalAccountByMemberSn(10L))
            .thenReturn(Optional.of(new ActiveLocalAccount(10L, 100L, "baro", "$2a$old", NOW)));
        when(passwordEncoder.matches("samepass1!", "$2a$old")).thenReturn(true);

        assertThatThrownBy(() -> passwordChangeService.changePassword(
            10L, "sid-1", new ChangePasswordRequest("pvt_1", "samepass1!", "samepass1!")
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.PASSWORD_SAME_AS_BEFORE);

        verify(passwordVerificationTokenRepository, never()).consume(anyLong(), anyString(), any(), any());
    }

    // ==================== API-USR-23 ====================

    @Test
    void API_USR_23_동일_PIN_변경_시도_시_422를_반환하고_승인_토큰을_소비하지_않는다() {
        when(pinApprovalTokenRepository.isChangePinTokenValid(10L, "pat_1", NOW)).thenReturn(true);
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), any())).thenReturn(true);
        when(pinChangePersistenceService.loadActiveMemberForPinChange(10L))
            .thenReturn(new ActivePinMember(10L, "$2a$oldpin", LocalDate.of(1999, 4, 15)));
        when(passwordEncoder.matches("258147", "$2a$oldpin")).thenReturn(true);

        assertThatThrownBy(() -> pinChangeService.changePin(10L, new ChangePinRequest("pat_1", "258147", "258147")))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.PIN_SAME_AS_BEFORE);

        verify(pinApprovalTokenRepository, never()).consumeChangePinToken(anyLong(), anyString(), any());
    }

    @Test
    void API_USR_23_PIN_변경_성공시_DB_커밋_후_잔여_승인_토큰을_일괄_무효화한다() {
        when(pinApprovalTokenRepository.isChangePinTokenValid(10L, "pat_1", NOW)).thenReturn(true);
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), any())).thenReturn(true);
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(10L), anyString())).thenReturn(true);
        when(pinChangePersistenceService.loadActiveMemberForPinChange(10L))
            .thenReturn(new ActivePinMember(10L, "$2a$oldpin", LocalDate.of(1999, 4, 15)));
        when(passwordEncoder.matches("369258", "$2a$oldpin")).thenReturn(false);
        when(passwordEncoder.encode("369258")).thenReturn("$2a$newpin");
        when(pinApprovalTokenRepository.consumeChangePinToken(10L, "pat_1", NOW)).thenReturn(true);
        when(pinChangePersistenceService.updatePinHashIfMatches(10L, "$2a$oldpin", "$2a$newpin", NOW))
            .thenReturn(true);

        pinChangeService.changePin(10L, new ChangePinRequest("pat_1", "369258", "369258"));

        verify(pinApprovalTokenRepository).revokeAllForMember(10L);
    }

    // ==================== API-USR-22 ====================

    @Test
    void API_USR_22_보관_미동의시_422_CONSENT_REQUIRED를_반환하고_토큰과_외부호출을_하지_않는다() {
        assertThatThrownBy(() -> memberWithdrawalService.withdraw(
            10L, "sid-1", new WithdrawMemberRequest("pvt_w", false)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.CONSENT_REQUIRED);

        verifyNoInteractions(passwordVerificationTokenRepository, contractClient, withdrawalPersistenceService);
    }

    @Test
    void API_USR_22_진행중_계약이_있으면_409_WITHDRAWAL_BLOCKED를_반환하고_토큰을_소비하지_않는다() {
        List<OpenContractItem> contracts = List.of(new OpenContractItem(55L, "BR-2026-0055", "REPAYING"));
        when(passwordVerificationTokenRepository.isValid(10L, "pvt_w", PasswordVerificationPurpose.WITHDRAW, NOW))
            .thenReturn(true);
        when(memberSessionRepository.findSession(10L))
            .thenReturn(Optional.of(new SessionSnapshot("sid-1", "USER", "dev-1")));
        when(contractClient.findActiveContracts(10L)).thenReturn(new ActiveContractsResponse(1, contracts));

        assertThatThrownBy(() -> memberWithdrawalService.withdraw(
            10L, "sid-1", new WithdrawMemberRequest("pvt_w", true)
        ))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                BusinessException be = (BusinessException) ex;
                assertThat(be.getErrorCode()).isEqualTo(UserErrorCode.WITHDRAWAL_BLOCKED);
                assertThat(be.getDetails()).containsEntry("openContracts", contracts);
            });

        verify(passwordVerificationTokenRepository, never()).consume(anyLong(), anyString(), any(), any());
        verify(withdrawalPersistenceService, never()).withdrawMemberWithConsent(anyLong(), any());
    }

    @Test
    void API_USR_22_계약_조회_장애시_503_UPSTREAM_UNAVAILABLE을_반환하고_탈퇴를_차단한다() {
        when(passwordVerificationTokenRepository.isValid(10L, "pvt_w", PasswordVerificationPurpose.WITHDRAW, NOW))
            .thenReturn(true);
        when(memberSessionRepository.findSession(10L))
            .thenReturn(Optional.of(new SessionSnapshot("sid-1", "USER", "dev-1")));
        when(contractClient.findActiveContracts(10L))
            .thenThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        assertThatThrownBy(() -> memberWithdrawalService.withdraw(
            10L, "sid-1", new WithdrawMemberRequest("pvt_w", true)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        verify(passwordVerificationTokenRepository, never()).consume(anyLong(), anyString(), any(), any());
    }

    @Test
    void API_USR_22_계약_조회_응답의_count가_null이면_503으로_탈퇴를_차단한다() {
        when(passwordVerificationTokenRepository.isValid(10L, "pvt_w", PasswordVerificationPurpose.WITHDRAW, NOW))
            .thenReturn(true);
        when(memberSessionRepository.findSession(10L))
            .thenReturn(Optional.of(new SessionSnapshot("sid-1", "USER", "dev-1")));
        when(contractClient.findActiveContracts(10L))
            .thenReturn(new ActiveContractsResponse(null, List.of()));

        assertThatThrownBy(() -> memberWithdrawalService.withdraw(
            10L, "sid-1", new WithdrawMemberRequest("pvt_w", true)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        verify(passwordVerificationTokenRepository, never()).consume(anyLong(), anyString(), any(), any());
    }

    @Test
    void API_USR_24_세대_선조회_후_비밀번호_변경_경합시_409_INVALID_STATE로_토큰_발급을_거절한다() {
        Member member = buildMember(10L, MemberStatus.ACTIVE, NOW.minus(Duration.ofDays(1)));
        MemberCredential local = MemberCredential.builder()
            .mbrSn(10L).certTypeCd(CredentialType.LOCAL).lgnId("baro2026").pswdHash("$2a$pw").build();

        when(passwordVerificationTokenRepository.currentGeneration(10L)).thenReturn("1");
        when(memberRepository.findById(10L)).thenReturn(Optional.of(member));
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(10L, CredentialType.LOCAL))
            .thenReturn(Optional.of(local));
        when(loginFailureRepository.reserveAttempt("pwdverify:10", 5L, Duration.ofMinutes(15))).thenReturn(1L);
        when(passwordEncoder.matches("ValidPass1!", "$2a$pw")).thenReturn(true);
        when(passwordVerificationTokenRepository.issueIfGenerationMatches(
            10L, PasswordVerificationPurpose.CHANGE_PASSWORD, "1", NOW, Duration.ofMinutes(5)
        )).thenReturn(Optional.empty());

        assertThatThrownBy(() -> passwordVerificationService.verifyCurrentPassword(
            10L, new PasswordVerificationRequest("ValidPass1!", PasswordVerificationPurpose.CHANGE_PASSWORD)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.INVALID_STATE);

        InOrder order = inOrder(
            passwordVerificationTokenRepository,
            memberRepository,
            memberCredentialRepository
        );
        order.verify(passwordVerificationTokenRepository).currentGeneration(10L);
        order.verify(memberRepository).findById(10L);
        order.verify(memberCredentialRepository).findByMbrSnAndCertTypeCd(10L, CredentialType.LOCAL);
        order.verify(passwordVerificationTokenRepository).issueIfGenerationMatches(
            10L, PasswordVerificationPurpose.CHANGE_PASSWORD, "1", NOW, Duration.ofMinutes(5)
        );
    }

    private static Member buildMember(Long sn, MemberStatus status, Instant crtDt) {
        Member member = Member.builder()
            .rlnm("홍길동")
            .brdt(LocalDate.of(1999, 4, 15))
            .telnoEnc(new byte[]{1, 2, 3})
            .telnoHash("tel-hash-" + sn)
            .ciHash("ci-hash-" + sn)
            .sttsCd(status)
            .crtDt(crtDt)
            .build();
        ReflectionTestUtils.setField(member, "sn", sn);
        return member;
    }
}
