package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.ResolvedPrimaryAccount;
import com.br.user.client.TradeAccountClient;
import com.br.user.dto.CompleteSignupRequest;
import com.br.user.dto.CompleteSignupResponse;
import com.br.user.dto.TermsAgreementRequest.AgreementItem;
import com.br.user.dto.TokenPair;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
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
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("API-USR-08 가입 완료 서비스 단위 테스트")
class SignupCompleteServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-22T08:00:00Z");

    @Mock
    private MemberRepository memberRepository;

    @Mock
    private MemberSessionRepository memberSessionRepository;

    @Mock
    private TradeAccountClient tradeAccountClient;

    @Mock
    private PiiCryptoService piiCryptoService;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private JwtTokenIssuer jwtTokenIssuer;

    @Mock
    private SignupCompletePersistenceService persistenceService;

    private SignupCompleteService service;

    @BeforeEach
    void setUp() {
        service = new SignupCompleteService(
            memberRepository,
            memberSessionRepository,
            new TermsCatalog(),
            tradeAccountClient,
            piiCryptoService,
            passwordEncoder,
            jwtTokenIssuer,
            persistenceService,
            Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
        );
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {" ", "9011234567890"})
    void 계좌번호_원문_유무에_따라_저장값을_만들고_가입과_세션_승격을_완료한다(String number) {
        Member pending = pendingMember(10L, "홍길동", LocalDate.of(1997, 4, 12), FIXED_NOW.minus(Duration.ofDays(1)));
        TokenPair userPair = new TokenPair("user.jwt", FIXED_NOW.plus(Duration.ofMinutes(15)), "user.rt", FIXED_NOW.plus(Duration.ofDays(14)));

        when(memberSessionRepository.isOnboardingSessionActive(10L, "sid-onb")).thenReturn(true);
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), eq(Duration.ofSeconds(15))))
            .thenReturn(true);
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(10L), anyString())).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(pending));
        ResolvedPrimaryAccount account = sampleAccount("홍길동", number);
        when(tradeAccountClient.resolveAccountForPrimary(10L, "acct_ref_mock_901_001"))
            .thenReturn(Optional.of(account));
        when(passwordEncoder.encode("258147")).thenReturn("$2a$10$pinHash");
        byte[] encrypted = {1, 2, 3};
        if (number == null || number.isBlank()) {
            when(piiCryptoService.encryptMaskedAccountNumber(account.maskedNumber())).thenReturn(encrypted);
            when(piiCryptoService.hashFintechUseNum(account.fintechUseNum())).thenReturn("acct-hash");
        } else {
            when(piiCryptoService.encryptAccountNumber(number)).thenReturn(encrypted);
            when(piiCryptoService.hashAccountNumber(number)).thenReturn("acct-hash");
        }
        when(jwtTokenIssuer.issueUserTokens(eq(10L), anyString(), eq(FIXED_NOW), eq(Duration.ofMinutes(15)), eq(Duration.ofDays(14))))
            .thenReturn(userPair);
        when(jwtTokenIssuer.hashRefreshToken("user.rt")).thenReturn("hashed-user-rt");
        when(memberSessionRepository.promoteOnboardingToUser(eq(10L), eq("sid-onb"), anyString(), eq("hashed-user-rt"), eq(userPair.refreshTokenExpiresAt()), eq(FIXED_NOW)))
            .thenReturn(true);

        CompleteSignupResponse response = service.completeSignup("10", "sid-onb", validRequest());

        assertThat(response.status()).isEqualTo("ACTIVE");
        assertThat(response.tokens()).isEqualTo(userPair);
        verify(persistenceService).activateMemberWithPrimaryAccount(
            eq(10L), eq("$2a$10$pinHash"), eq(account), eq(encrypted), eq("acct-hash"), any(), eq(FIXED_NOW), eq(Duration.ofDays(7))
        );
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @Test
    void 사전_ONBOARDING_세션이_일치하지_않으면_401_UNAUTHENTICATED를_던진다() {
        when(memberSessionRepository.isOnboardingSessionActive(10L, "sid-stale")).thenReturn(false);

        assertThatThrownBy(() -> service.completeSignup("10", "sid-stale", validRequest()))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(memberRepository, tradeAccountClient, persistenceService);
    }

    @Test
    void 쉬운_PIN이면_422_PIN_POLICY를_던진다() {
        Member pending = pendingMember(10L, "홍길동", LocalDate.of(1997, 4, 12), FIXED_NOW.minus(Duration.ofDays(1)));
        when(memberSessionRepository.isOnboardingSessionActive(10L, "sid-onb")).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(pending));

        CompleteSignupRequest badPin = new CompleteSignupRequest("111482", "111482", "acct_ref_mock_901_001", validConsents());
        assertThatThrownBy(() -> service.completeSignup("10", "sid-onb", badPin))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PIN_POLICY);
        verifyNoInteractions(tradeAccountClient, persistenceService);
    }

    @Test
    void PIN과_PIN_확인이_다르면_422_PIN_CONFIRM_MISMATCH를_던진다() {
        Member pending = pendingMember(10L, "홍길동", LocalDate.of(1997, 4, 12), FIXED_NOW.minus(Duration.ofDays(1)));
        when(memberSessionRepository.isOnboardingSessionActive(10L, "sid-onb")).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(pending));

        CompleteSignupRequest mismatch = new CompleteSignupRequest("258147", "482619", "acct_ref_mock_901_001", validConsents());
        assertThatThrownBy(() -> service.completeSignup("10", "sid-onb", mismatch))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PIN_CONFIRM_MISMATCH);
    }

    @Test
    void 오픈뱅킹_필수_동의가_누락되면_422_CONSENT_REQUIRED를_던진다() {
        Member pending = pendingMember(10L, "홍길동", LocalDate.of(1997, 4, 12), FIXED_NOW.minus(Duration.ofDays(1)));
        when(memberSessionRepository.isOnboardingSessionActive(10L, "sid-onb")).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(pending));

        CompleteSignupRequest missingConsent = new CompleteSignupRequest(
            "258147", "258147", "acct_ref_mock_901_001",
            List.of(new AgreementItem("terms-ob-inquiry", "2026-12-01", true))
        );
        assertThatThrownBy(() -> service.completeSignup("10", "sid-onb", missingConsent))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.CONSENT_REQUIRED);
    }

    @Test
    void 후보에_없는_계좌이면_422_ACCOUNT_NOT_CANDIDATE를_던진다() {
        Member pending = pendingMember(10L, "홍길동", LocalDate.of(1997, 4, 12), FIXED_NOW.minus(Duration.ofDays(1)));
        when(memberSessionRepository.isOnboardingSessionActive(10L, "sid-onb")).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(pending));
        when(tradeAccountClient.resolveAccountForPrimary(10L, "acct_ref_mock_901_001")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.completeSignup("10", "sid-onb", validRequest()))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.ACCOUNT_NOT_CANDIDATE);
    }

    @Test
    void 예금주와_본인인증_실명이_다르면_422_ACCOUNT_OWNER_MISMATCH를_던진다() {
        Member pending = pendingMember(10L, "홍길동", LocalDate.of(1997, 4, 12), FIXED_NOW.minus(Duration.ofDays(1)));
        when(memberSessionRepository.isOnboardingSessionActive(10L, "sid-onb")).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(pending));
        when(tradeAccountClient.resolveAccountForPrimary(10L, "acct_ref_mock_901_001"))
            .thenReturn(Optional.of(sampleAccount("김철수")));

        assertThatThrownBy(() -> service.completeSignup("10", "sid-onb", validRequest()))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.ACCOUNT_OWNER_MISMATCH);
    }

    @Test
    void DB_커밋_후_Valkey_CAS가_불일치하면_기존_세션을_보존하고_401을_던진다() {
        Member pending = pendingMember(10L, "홍길동", LocalDate.of(1997, 4, 12), FIXED_NOW.minus(Duration.ofDays(1)));
        TokenPair userPair = new TokenPair("user.jwt", FIXED_NOW.plus(Duration.ofMinutes(15)), "user.rt", FIXED_NOW.plus(Duration.ofDays(14)));

        when(memberSessionRepository.isOnboardingSessionActive(10L, "sid-onb")).thenReturn(true);
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), eq(Duration.ofSeconds(15))))
            .thenReturn(true);
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(10L), anyString())).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(pending));
        when(tradeAccountClient.resolveAccountForPrimary(10L, "acct_ref_mock_901_001"))
            .thenReturn(Optional.of(sampleAccount("홍길동")));
        when(passwordEncoder.encode("258147")).thenReturn("$2a$10$pinHash");
        when(piiCryptoService.encryptAccountNumber("9011234567890")).thenReturn(new byte[] {1});
        when(piiCryptoService.hashAccountNumber("9011234567890")).thenReturn("acct-hash");
        when(jwtTokenIssuer.issueUserTokens(eq(10L), anyString(), eq(FIXED_NOW), any(), any())).thenReturn(userPair);
        when(jwtTokenIssuer.hashRefreshToken("user.rt")).thenReturn("hashed-user-rt");
        when(memberSessionRepository.promoteOnboardingToUser(eq(10L), eq("sid-onb"), anyString(), eq("hashed-user-rt"), any(), eq(FIXED_NOW)))
            .thenReturn(false);

        assertThatThrownBy(() -> service.completeSignup("10", "sid-onb", validRequest()))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UNAUTHENTICATED);
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @Test
    void DB_커밋_후_Valkey_장애가_발생하면_503_UPSTREAM_UNAVAILABLE을_던진다() {
        Member pending = pendingMember(10L, "홍길동", LocalDate.of(1997, 4, 12), FIXED_NOW.minus(Duration.ofDays(1)));
        TokenPair userPair = new TokenPair("user.jwt", FIXED_NOW.plus(Duration.ofMinutes(15)), "user.rt", FIXED_NOW.plus(Duration.ofDays(14)));

        when(memberSessionRepository.isOnboardingSessionActive(10L, "sid-onb")).thenReturn(true);
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), eq(Duration.ofSeconds(15))))
            .thenReturn(true);
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(10L), anyString())).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(pending));
        when(tradeAccountClient.resolveAccountForPrimary(10L, "acct_ref_mock_901_001"))
            .thenReturn(Optional.of(sampleAccount("홍길동")));
        when(passwordEncoder.encode("258147")).thenReturn("$2a$10$pinHash");
        when(piiCryptoService.encryptAccountNumber("9011234567890")).thenReturn(new byte[] {1});
        when(piiCryptoService.hashAccountNumber("9011234567890")).thenReturn("acct-hash");
        when(jwtTokenIssuer.issueUserTokens(eq(10L), anyString(), eq(FIXED_NOW), any(), any())).thenReturn(userPair);
        when(jwtTokenIssuer.hashRefreshToken("user.rt")).thenReturn("hashed-user-rt");
        when(memberSessionRepository.promoteOnboardingToUser(eq(10L), eq("sid-onb"), anyString(), eq("hashed-user-rt"), any(), eq(FIXED_NOW)))
            .thenThrow(new QueryTimeoutException("valkey timeout"));

        assertThatThrownBy(() -> service.completeSignup("10", "sid-onb", validRequest()))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @Test
    void 사전_검증_통과_후_다른_기기가_세션을_교체했으면_DB를_커밋하지_않고_401을_던진다() {
        Member pending = pendingMember(10L, "홍길동", LocalDate.of(1997, 4, 12), FIXED_NOW.minus(Duration.ofDays(1)));
        TokenPair userPair = new TokenPair("user.jwt", FIXED_NOW.plus(Duration.ofMinutes(15)), "user.rt", FIXED_NOW.plus(Duration.ofDays(14)));

        // 1단계 사전 검증은 통과, 4단계 락 안 재확인 시 이미 다른 기기로 교체되어 false
        when(memberSessionRepository.isOnboardingSessionActive(10L, "sid-onb")).thenReturn(true, false);
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), eq(Duration.ofSeconds(15))))
            .thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(pending));
        when(tradeAccountClient.resolveAccountForPrimary(10L, "acct_ref_mock_901_001"))
            .thenReturn(Optional.of(sampleAccount("홍길동")));
        when(passwordEncoder.encode("258147")).thenReturn("$2a$10$pinHash");
        when(piiCryptoService.encryptAccountNumber("9011234567890")).thenReturn(new byte[] {1});
        when(piiCryptoService.hashAccountNumber("9011234567890")).thenReturn("acct-hash");
        when(jwtTokenIssuer.issueUserTokens(eq(10L), anyString(), eq(FIXED_NOW), any(), any())).thenReturn(userPair);
        when(jwtTokenIssuer.hashRefreshToken("user.rt")).thenReturn("hashed-user-rt");

        assertThatThrownBy(() -> service.completeSignup("10", "sid-onb", validRequest()))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UNAUTHENTICATED);

        verifyNoInteractions(persistenceService);
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(10L), anyString());
    }

    @Test
    void 회원_생애주기_락_획득에_실패하면_DB를_커밋하지_않고_503을_던진다() {
        Member pending = pendingMember(10L, "홍길동", LocalDate.of(1997, 4, 12), FIXED_NOW.minus(Duration.ofDays(1)));
        TokenPair userPair = new TokenPair("user.jwt", FIXED_NOW.plus(Duration.ofMinutes(15)), "user.rt", FIXED_NOW.plus(Duration.ofDays(14)));

        when(memberSessionRepository.isOnboardingSessionActive(10L, "sid-onb")).thenReturn(true);
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), eq(Duration.ofSeconds(15))))
            .thenReturn(false);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(pending));
        when(tradeAccountClient.resolveAccountForPrimary(10L, "acct_ref_mock_901_001"))
            .thenReturn(Optional.of(sampleAccount("홍길동")));
        when(passwordEncoder.encode("258147")).thenReturn("$2a$10$pinHash");
        when(piiCryptoService.encryptAccountNumber("9011234567890")).thenReturn(new byte[] {1});
        when(piiCryptoService.hashAccountNumber("9011234567890")).thenReturn("acct-hash");
        when(jwtTokenIssuer.issueUserTokens(eq(10L), anyString(), eq(FIXED_NOW), any(), any())).thenReturn(userPair);
        when(jwtTokenIssuer.hashRefreshToken("user.rt")).thenReturn("hashed-user-rt");

        assertThatThrownBy(() -> service.completeSignup("10", "sid-onb", validRequest()))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        verifyNoInteractions(persistenceService);
    }

    @Test
    void 락_해제_중_Valkey_장애가_발생해도_정상_200_응답을_보존한다() {
        Member pending = pendingMember(10L, "홍길동", LocalDate.of(1997, 4, 12), FIXED_NOW.minus(Duration.ofDays(1)));
        TokenPair userPair = new TokenPair("user.jwt", FIXED_NOW.plus(Duration.ofMinutes(15)), "user.rt", FIXED_NOW.plus(Duration.ofDays(14)));

        when(memberSessionRepository.isOnboardingSessionActive(10L, "sid-onb")).thenReturn(true);
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(10L), anyString(), eq(Duration.ofSeconds(15))))
            .thenReturn(true);
        when(memberSessionRepository.isMemberLifecycleLockHeldBy(eq(10L), anyString())).thenReturn(true);
        when(memberRepository.findById(10L)).thenReturn(Optional.of(pending));
        when(tradeAccountClient.resolveAccountForPrimary(10L, "acct_ref_mock_901_001"))
            .thenReturn(Optional.of(sampleAccount("홍길동")));
        when(passwordEncoder.encode("258147")).thenReturn("$2a$10$pinHash");
        when(piiCryptoService.encryptAccountNumber("9011234567890")).thenReturn(new byte[] {1});
        when(piiCryptoService.hashAccountNumber("9011234567890")).thenReturn("acct-hash");
        when(jwtTokenIssuer.issueUserTokens(eq(10L), anyString(), eq(FIXED_NOW), any(), any())).thenReturn(userPair);
        when(jwtTokenIssuer.hashRefreshToken("user.rt")).thenReturn("hashed-user-rt");
        when(memberSessionRepository.promoteOnboardingToUser(eq(10L), eq("sid-onb"), anyString(), eq("hashed-user-rt"), any(), eq(FIXED_NOW)))
            .thenReturn(true);
        when(memberSessionRepository.releaseMemberLifecycleLock(eq(10L), anyString()))
            .thenThrow(new QueryTimeoutException("valkey timeout on unlock"));

        CompleteSignupResponse response = service.completeSignup("10", "sid-onb", validRequest());

        assertThat(response.status()).isEqualTo("ACTIVE");
        assertThat(response.tokens()).isEqualTo(userPair);
    }

    private static Member pendingMember(Long sn, String name, LocalDate birthDate, Instant createdAt) {
        Member member = Member.builder()
            .rlnm(name)
            .brdt(birthDate)
            .sttsCd(MemberStatus.PENDING)
            .crtDt(createdAt)
            .build();
        ReflectionTestUtils.setField(member, "sn", sn);
        return member;
    }

    private static ResolvedPrimaryAccount sampleAccount(String holderName) {
        return sampleAccount(holderName, "9011234567890");
    }

    private static ResolvedPrimaryAccount sampleAccount(String holderName, String number) {
        return new ResolvedPrimaryAccount(
            "acct_ref_mock_901_001",
            "901",
            "모의은행 A",
            "모의은행 A 입출금",
            "901-***-***123",
            holderName,
            "199000000000000000000001",
            number,
            FIXED_NOW
        );
    }

    private static List<AgreementItem> validConsents() {
        return List.of(
            new AgreementItem("terms-ob-inquiry", "2026-12-01", true),
            new AgreementItem("terms-ob-withdraw", "2026-12-01", true)
        );
    }

    private static CompleteSignupRequest validRequest() {
        return new CompleteSignupRequest("258147", "258147", "acct_ref_mock_901_001", validConsents());
    }
}
