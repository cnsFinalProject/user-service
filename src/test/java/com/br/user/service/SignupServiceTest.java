package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.VerifiedIdentity;
import com.br.user.dto.LoginIdAvailabilityResponse;
import com.br.user.dto.SignupIdentityRequest;
import com.br.user.dto.SignupIdentityResponse;
import com.br.user.dto.SignupStartRequest;
import com.br.user.dto.SignupStartResponse;
import com.br.user.dto.TermsAgreementRequest;
import com.br.user.dto.TermsAgreementRequest.AgreementItem;
import com.br.user.dto.TermsAgreementResponse;
import com.br.user.dto.TermsListResponse;
import com.br.user.dto.TokenPair;
import com.br.user.entity.CredentialType;
import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.entity.TermsCode;
import com.br.user.repository.IdentityVerificationTicket;
import com.br.user.repository.IdentityVerificationTicketRepository;
import com.br.user.repository.IdentityVerificationTicketRepository.SignupCompletionLockResult;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.SignupReservationRepository;
import com.br.user.repository.SignupReservationRepository.AgreedTermsRecord;
import com.br.user.repository.SignupReservationRepository.CompletedSignupRecord;
import com.br.user.repository.SignupReservationRepository.SignupReservation;
import com.br.user.service.SignupPersistenceService.ConfirmedSignup;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
@DisplayName("API-USR-01·02 회원가입 서비스 단위 테스트")
class SignupServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-18T06:00:00Z");

    @Mock
    private IdentityVerificationService identityVerificationService;

    @Mock
    private IdentityVerificationTicketRepository identityVerificationTicketRepository;

    @Mock
    private MemberRepository memberRepository;

    @Mock
    private MemberCredentialRepository memberCredentialRepository;

    @Mock
    private SignupReservationRepository signupReservationRepository;

    @Mock
    private MemberSessionRepository memberSessionRepository;

    @Mock
    private SignupPersistenceService signupPersistenceService;

    @Mock
    private PiiCryptoService piiCryptoService;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private JwtTokenIssuer jwtTokenIssuer;

    private SignupService signupService;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        signupService = new SignupService(
            identityVerificationService,
            identityVerificationTicketRepository,
            new TermsCatalog(),
            memberRepository,
            memberCredentialRepository,
            signupReservationRepository,
            memberSessionRepository,
            signupPersistenceService,
            piiCryptoService,
            passwordEncoder,
            jwtTokenIssuer,
            fixedClock
        );
    }

    // --- API-USR-01 아이디 중복 확인 ---

    @Test
    void 예약도_없고_가입된_회원도_없으면_사용_가능하다() {
        when(signupReservationRepository.existsReservedLoginId("baro01")).thenReturn(false);
        when(memberCredentialRepository.findByLgnId("baro01")).thenReturn(Optional.empty());

        LoginIdAvailabilityResponse response = signupService.checkLoginIdAvailability("baro01");

        assertThat(response.available()).isTrue();
    }

    @Test
    void 발키_임시_예약이_유효하면_DB를_조회하지_않고_사용_불가를_반환한다() {
        when(signupReservationRepository.existsReservedLoginId("baro01")).thenReturn(true);

        LoginIdAvailabilityResponse response = signupService.checkLoginIdAvailability("baro01");

        assertThat(response.available()).isFalse();
        verifyNoInteractions(memberCredentialRepository, memberRepository);
    }

    @Test
    void 이미_임시_예약된_아이디로_가입_시작시_DB조회와_BCrypt_연산_없이_즉시_409를_반환한다() {
        when(signupReservationRepository.existsReservedLoginId("baro01")).thenReturn(true);

        var request = new SignupStartRequest("baro01", "Pass1234!", "Pass1234!");
        assertThatThrownBy(() -> signupService.startSignup(request))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(UserErrorCode.LOGIN_ID_TAKEN));

        verifyNoInteractions(memberCredentialRepository, memberRepository, passwordEncoder, jwtTokenIssuer);
        verify(signupReservationRepository, never()).reserveSignup(any(), any(), any(), any(), any(), any());
    }

    @Test
    void 정회원이_점유한_아이디는_사용_불가다() {
        MemberCredential credential = MemberCredential.builder()
            .mbrSn(10L)
            .certTypeCd(CredentialType.LOCAL)
            .lgnId("active01")
            .pswdHash("hashed")
            .build();
        Member activeMember = Member.builder()
            .sttsCd(MemberStatus.ACTIVE)
            .crtDt(FIXED_NOW.minus(Duration.ofDays(30)))
            .build();

        when(signupReservationRepository.existsReservedLoginId("active01")).thenReturn(false);
        when(memberCredentialRepository.findByLgnId("active01")).thenReturn(Optional.of(credential));
        when(memberRepository.findById(10L)).thenReturn(Optional.of(activeMember));

        LoginIdAvailabilityResponse response = signupService.checkLoginIdAvailability("active01");

        assertThat(response.available()).isFalse();
    }

    @Test
    void 가입_대기가_7일_이내이면_사용_불가다() {
        MemberCredential credential = MemberCredential.builder()
            .mbrSn(20L)
            .certTypeCd(CredentialType.LOCAL)
            .lgnId("pending01")
            .pswdHash("hashed")
            .build();
        Member validPending = Member.builder()
            .sttsCd(MemberStatus.PENDING)
            .crtDt(FIXED_NOW.minus(Duration.ofDays(7)).plusSeconds(1))
            .build();

        when(signupReservationRepository.existsReservedLoginId("pending01")).thenReturn(false);
        when(memberCredentialRepository.findByLgnId("pending01")).thenReturn(Optional.of(credential));
        when(memberRepository.findById(20L)).thenReturn(Optional.of(validPending));

        LoginIdAvailabilityResponse response = signupService.checkLoginIdAvailability("pending01");

        assertThat(response.available()).isFalse();
    }

    @Test
    void 가입_대기가_7일을_지났으면_만료로_판정해_사용_가능하다() {
        MemberCredential credential = MemberCredential.builder()
            .mbrSn(30L)
            .certTypeCd(CredentialType.LOCAL)
            .lgnId("expired01")
            .pswdHash("hashed")
            .build();
        Member expiredPending = Member.builder()
            .sttsCd(MemberStatus.PENDING)
            .crtDt(FIXED_NOW.minus(Duration.ofDays(7)))
            .build();

        when(signupReservationRepository.existsReservedLoginId("expired01")).thenReturn(false);
        when(memberCredentialRepository.findByLgnId("expired01")).thenReturn(Optional.of(credential));
        when(memberRepository.findById(30L)).thenReturn(Optional.of(expiredPending));

        LoginIdAvailabilityResponse response = signupService.checkLoginIdAvailability("expired01");

        assertThat(response.available()).isTrue();
    }

    // --- API-USR-02 회원가입 시작 ---

    @Test
    void 유효한_가입_시작_요청이면_발키에_30분_예약하고_TERMS와_토큰을_반환한다() {
        SignupStartRequest request = new SignupStartRequest("baro2026", "pass1234!", "pass1234!");
        Instant expiresAt = FIXED_NOW.plus(Duration.ofMinutes(30));
        TokenPair issued = new TokenPair("access.jwt.token", expiresAt, "opaque-refresh", expiresAt);

        when(memberCredentialRepository.findByLgnId("baro2026")).thenReturn(Optional.empty());
        when(passwordEncoder.encode("pass1234!")).thenReturn("$2a$10$encodedHash");
        when(jwtTokenIssuer.issueSignupTokens(anyString(), eq(Duration.ofMinutes(30)))).thenReturn(issued);
        when(jwtTokenIssuer.hashRefreshToken("opaque-refresh")).thenReturn("sha256-refresh");
        when(signupReservationRepository.reserveSignup(
            anyString(),
            eq("baro2026"),
            eq("$2a$10$encodedHash"),
            eq("sha256-refresh"),
            eq(FIXED_NOW.plus(Duration.ofMinutes(30))),
            eq(Duration.ofMinutes(30))
        )).thenReturn(true);

        SignupStartResponse response = signupService.startSignup(request);

        assertThat(response.nextStep()).isEqualTo("TERMS");
        assertThat(response.tokens()).isEqualTo(issued);
        verify(signupReservationRepository).reserveSignup(
            anyString(),
            eq("baro2026"),
            eq("$2a$10$encodedHash"),
            eq("sha256-refresh"),
            eq(FIXED_NOW.plus(Duration.ofMinutes(30))),
            eq(Duration.ofMinutes(30))
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"a1!abcd", "abcdefg1", "abcdefg!", "1234567!", "PASS1234!", "pass 1234!"})
    void 비밀번호_정책을_위반하면_PASSWORD_POLICY_오류를_던진다(String weakPassword) {
        SignupStartRequest request = new SignupStartRequest("baro2026", weakPassword, weakPassword);

        assertThatThrownBy(() -> signupService.startSignup(request))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PASSWORD_POLICY);
        verifyNoInteractions(memberCredentialRepository, signupReservationRepository);
    }

    @Test
    void 비밀번호와_비밀번호_확인이_다르면_PASSWORD_CONFIRM_MISMATCH_오류를_던진다() {
        SignupStartRequest request = new SignupStartRequest("baro2026", "pass1234!", "pass1234?");

        assertThatThrownBy(() -> signupService.startSignup(request))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PASSWORD_CONFIRM_MISMATCH);
        verifyNoInteractions(memberCredentialRepository, signupReservationRepository);
    }

    @Test
    void 이미_DB에서_점유_중인_아이디로_가입_시작하면_LOGIN_ID_TAKEN_오류를_던진다() {
        SignupStartRequest request = new SignupStartRequest("active01", "pass1234!", "pass1234!");
        MemberCredential credential = MemberCredential.builder()
            .mbrSn(10L)
            .certTypeCd(CredentialType.LOCAL)
            .lgnId("active01")
            .pswdHash("hashed")
            .build();
        Member activeMember = Member.builder()
            .sttsCd(MemberStatus.ACTIVE)
            .crtDt(FIXED_NOW.minus(Duration.ofDays(5)))
            .build();

        when(memberCredentialRepository.findByLgnId("active01")).thenReturn(Optional.of(credential));
        when(memberRepository.findById(10L)).thenReturn(Optional.of(activeMember));

        assertThatThrownBy(() -> signupService.startSignup(request))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.LOGIN_ID_TAKEN);
        verify(signupReservationRepository).existsReservedLoginId("active01");
        verify(signupReservationRepository, never()).reserveSignup(any(), any(), any(), any(), any(), any());
    }

    @Test
    void 동시_요청으로_발키_아이디_선점에_실패하면_LOGIN_ID_TAKEN_오류를_던진다() {
        SignupStartRequest request = new SignupStartRequest("baro2026", "pass1234!", "pass1234!");
        Instant expiresAt = FIXED_NOW.plus(Duration.ofMinutes(30));
        TokenPair issued = new TokenPair("access.jwt.token", expiresAt, "opaque-refresh", expiresAt);

        when(memberCredentialRepository.findByLgnId("baro2026")).thenReturn(Optional.empty());
        when(passwordEncoder.encode("pass1234!")).thenReturn("$2a$10$encodedHash");
        when(jwtTokenIssuer.issueSignupTokens(anyString(), any())).thenReturn(issued);
        when(jwtTokenIssuer.hashRefreshToken("opaque-refresh")).thenReturn("sha256-refresh");
        when(signupReservationRepository.reserveSignup(anyString(), eq("baro2026"), anyString(), anyString(), any(), any()))
            .thenReturn(false);

        assertThatThrownBy(() -> signupService.startSignup(request))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.LOGIN_ID_TAKEN);
    }

    @Test
    void 실제_BCrypt로_UTF8_72바이트_이하_비밀번호는_ASCII와_다중바이트_모두_성공한다() {
        SignupService realBcryptService = new SignupService(
            identityVerificationService,
            identityVerificationTicketRepository,
            new TermsCatalog(),
            memberRepository,
            memberCredentialRepository,
            signupReservationRepository,
            memberSessionRepository,
            signupPersistenceService,
            piiCryptoService,
            new BCryptPasswordEncoder(4),
            jwtTokenIssuer,
            Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
        );
        // ASCII 정확히 72바이트: "a1!" (3B) + 'a' * 69 (69B) = 72B
        String ascii72Bytes = "a1!" + "a".repeat(69);
        // 다중 바이트(한글 1글자 = UTF-8 3바이트): "a1!" (3B) + "가" * 23 (69B) = 26자, 정확히 72B
        String multibyte72Bytes = "a1!" + "가".repeat(23);
        assertThat(ascii72Bytes.getBytes(StandardCharsets.UTF_8)).hasSize(72);
        assertThat(multibyte72Bytes.getBytes(StandardCharsets.UTF_8)).hasSize(72);

        Instant expiresAt = FIXED_NOW.plus(Duration.ofMinutes(30));
        TokenPair issued = new TokenPair("access.jwt.token", expiresAt, "opaque-refresh", expiresAt);
        when(memberCredentialRepository.findByLgnId(anyString())).thenReturn(Optional.empty());
        when(jwtTokenIssuer.issueSignupTokens(anyString(), eq(Duration.ofMinutes(30)))).thenReturn(issued);
        when(jwtTokenIssuer.hashRefreshToken("opaque-refresh")).thenReturn("sha256-refresh");
        when(signupReservationRepository.reserveSignup(anyString(), anyString(), anyString(), anyString(), any(), any()))
            .thenReturn(true);

        SignupStartResponse asciiResponse = realBcryptService.startSignup(
            new SignupStartRequest("baro2026", ascii72Bytes, ascii72Bytes)
        );
        SignupStartResponse multibyteResponse = realBcryptService.startSignup(
            new SignupStartRequest("baro2027", multibyte72Bytes, multibyte72Bytes)
        );

        assertThat(asciiResponse.nextStep()).isEqualTo("TERMS");
        assertThat(multibyteResponse.nextStep()).isEqualTo("TERMS");
    }

    @Test
    void UTF8_72바이트를_초과하는_비밀번호는_글자_수와_무관하게_PASSWORD_POLICY를_던진다() {
        SignupService realBcryptService = new SignupService(
            identityVerificationService,
            identityVerificationTicketRepository,
            new TermsCatalog(),
            memberRepository,
            memberCredentialRepository,
            signupReservationRepository,
            memberSessionRepository,
            signupPersistenceService,
            piiCryptoService,
            new BCryptPasswordEncoder(4),
            jwtTokenIssuer,
            Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
        );
        // ASCII 73바이트
        String ascii73Bytes = "a1!" + "a".repeat(70);
        // 다중 바이트: 27자(< 72자)지만 UTF-8 75바이트(> 72B)
        String multibyte75Bytes = "a1!" + "가".repeat(24);
        assertThat(ascii73Bytes.getBytes(StandardCharsets.UTF_8)).hasSize(73);
        assertThat(multibyte75Bytes.length()).isLessThan(72);
        assertThat(multibyte75Bytes.getBytes(StandardCharsets.UTF_8)).hasSize(75);

        assertThatThrownBy(() -> realBcryptService.startSignup(
            new SignupStartRequest("baro2026", ascii73Bytes, ascii73Bytes)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PASSWORD_POLICY);

        assertThatThrownBy(() -> realBcryptService.startSignup(
            new SignupStartRequest("baro2026", multibyte75Bytes, multibyte75Bytes)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PASSWORD_POLICY);

        verifyNoInteractions(memberCredentialRepository, signupReservationRepository);
    }

    // --- API-USR-03 약관 목록 조회 ---

    @Test
    void SIGNUP_범위_약관_조회_시_필수_3종을_반환한다() {
        TermsListResponse response = signupService.getTerms("SIGNUP");

        assertThat(response.items())
            .extracting("code")
            .containsExactly(TermsCode.SERVICE, TermsCode.PRIVACY, TermsCode.ESIGN);
    }

    @Test
    void OPENBANKING_범위_약관_조회_시_필수_2종을_반환한다() {
        TermsListResponse response = signupService.getTerms("OPENBANKING");

        assertThat(response.items())
            .extracting("code")
            .containsExactly(TermsCode.OPENBANKING_INQUIRY, TermsCode.OPENBANKING_WITHDRAW);
    }

    @Test
    void 지원하지_않는_약관_범위면_400_VALIDATION_FAILED를_던진다() {
        assertThatThrownBy(() -> signupService.getTerms("UNKNOWN"))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.VALIDATION_FAILED);
    }

    // --- API-USR-04 약관 동의 및 서버 본인인증 ID 발급 ---

    @Test
    void 필수_약관_3종_동의_시_예약에_기록하고_본인인증_ID를_발급한다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        TermsAgreementRequest request = validSignupTermsRequest();
        when(signupReservationRepository.recordTermsAgreement(eq(signupId), any(), eq(FIXED_NOW)))
            .thenReturn(Optional.of(FIXED_NOW));
        when(identityVerificationService.issueForSignup(signupId))
            .thenReturn("iv_11112222333344445555666677778888");

        TermsAgreementResponse response = signupService.agreeTerms(signupId, request);

        assertThat(response.agreedAt()).isEqualTo(FIXED_NOW);
        assertThat(response.nextStep()).isEqualTo("IDENTITY");
        assertThat(response.identityVerificationId()).isEqualTo("iv_11112222333344445555666677778888");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "not-a-uuid", "1-2-3-4-5"})
    void X_Signup_Id_헤더가_없거나_표준_UUID가_아니면_401_UNAUTHENTICATED를_던진다(String invalidSignupId) {
        assertThatThrownBy(() -> signupService.agreeTerms(invalidSignupId, validSignupTermsRequest()))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(signupReservationRepository, identityVerificationService);
    }

    @Test
    void 필수_약관_중_하나라도_미동의거나_누락되면_422_TERMS_REQUIRED를_던진다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        TermsAgreementRequest notAgreed = new TermsAgreementRequest(List.of(
            new AgreementItem("terms-service", TermsCatalog.CURRENT_VERSION, true),
            new AgreementItem("terms-privacy", TermsCatalog.CURRENT_VERSION, false),
            new AgreementItem("terms-esign", TermsCatalog.CURRENT_VERSION, true)
        ));
        TermsAgreementRequest missingRequired = new TermsAgreementRequest(List.of(
            new AgreementItem("terms-service", TermsCatalog.CURRENT_VERSION, true),
            new AgreementItem("terms-privacy", TermsCatalog.CURRENT_VERSION, true)
        ));

        assertThatThrownBy(() -> signupService.agreeTerms(signupId, notAgreed))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.TERMS_REQUIRED);
        assertThatThrownBy(() -> signupService.agreeTerms(signupId, missingRequired))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.TERMS_REQUIRED);
    }

    @Test
    void 약관_버전이_최신과_다르면_422_TERMS_VERSION_MISMATCH를_던진다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        TermsAgreementRequest oldVersion = new TermsAgreementRequest(List.of(
            new AgreementItem("terms-service", "2025-01-01", true),
            new AgreementItem("terms-privacy", TermsCatalog.CURRENT_VERSION, true),
            new AgreementItem("terms-esign", TermsCatalog.CURRENT_VERSION, true)
        ));

        assertThatThrownBy(() -> signupService.agreeTerms(signupId, oldVersion))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.TERMS_VERSION_MISMATCH);
    }

    @Test
    void 범위_외_약관ID나_중복_약관ID는_400_VALIDATION_FAILED를_던진다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        TermsAgreementRequest outOfScope = new TermsAgreementRequest(List.of(
            new AgreementItem("terms-service", TermsCatalog.CURRENT_VERSION, true),
            new AgreementItem("terms-privacy", TermsCatalog.CURRENT_VERSION, true),
            new AgreementItem("terms-ob-inquiry", TermsCatalog.CURRENT_VERSION, true)
        ));
        TermsAgreementRequest duplicate = new TermsAgreementRequest(List.of(
            new AgreementItem("terms-service", TermsCatalog.CURRENT_VERSION, true),
            new AgreementItem("terms-service", TermsCatalog.CURRENT_VERSION, true),
            new AgreementItem("terms-esign", TermsCatalog.CURRENT_VERSION, true)
        ));

        assertThatThrownBy(() -> signupService.agreeTerms(signupId, outOfScope))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> signupService.agreeTerms(signupId, duplicate))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.VALIDATION_FAILED);
    }

    @Test
    void 가입_예약이_만료되었으면_약관_동의는_410_SIGNUP_EXPIRED를_던진다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        when(signupReservationRepository.recordTermsAgreement(eq(signupId), any(), eq(FIXED_NOW)))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> signupService.agreeTerms(signupId, validSignupTermsRequest()))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.SIGNUP_EXPIRED);
        verifyNoInteractions(identityVerificationService);
    }

    // --- API-USR-05 가입 본인인증 완료 검증 및 PENDING 확정 ---

    @Test
    void 본인인증이_완료되면_DB_확정_후_ONBOARDING_세션을_저장하고_복구키_저장_후_예약과_티켓을_정리한다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        String ivId = "iv_11112222333344445555666677778888";
        SignupReservation reservation = new SignupReservation("baro2026", "$2a$10$hash", "rt-hash", FIXED_NOW.plus(Duration.ofMinutes(20)));
        AgreedTermsRecord agreed = new AgreedTermsRecord(FIXED_NOW.minusSeconds(10), Map.of(
            TermsCode.SERVICE, "2026-12-01",
            TermsCode.PRIVACY, "2026-12-01",
            TermsCode.ESIGN, "2026-12-01"
        ));
        IdentityVerificationTicket ticket = new IdentityVerificationTicket(ivId, IdentityVerificationPurpose.SIGNUP, signupId, FIXED_NOW.minusSeconds(10));
        // FIXED_NOW = 2026-12-18T06:00:00Z (KST 2026-12-18 15:00) → 2007-12-18 출생은 만 19세 생일 당일(성년)
        VerifiedIdentity verified = new VerifiedIdentity(ivId, "raw-ci", "홍길동", LocalDate.of(2007, 12, 18), "01012345678", FIXED_NOW.minusSeconds(2));
        Instant pendingExpiresAt = FIXED_NOW.plus(Duration.ofDays(7));
        TokenPair onboardingPair = new TokenPair("onboarding.jwt", FIXED_NOW.plus(Duration.ofMinutes(15)), "onboarding.rt", pendingExpiresAt);

        Member latestPending = Member.builder()
            .rlnm("홍길동")
            .brdt(LocalDate.of(2007, 12, 18))
            .sttsCd(MemberStatus.PENDING)
            .crtDt(FIXED_NOW)
            .build();
        ReflectionTestUtils.setField(latestPending, "sn", 77L);

        when(signupReservationRepository.findCompletedSignup(signupId)).thenReturn(Optional.empty());
        when(signupReservationRepository.findReservation(signupId)).thenReturn(Optional.of(reservation));
        when(signupReservationRepository.findTermsAgreement(signupId)).thenReturn(Optional.of(agreed));
        when(identityVerificationTicketRepository.findSignupTicket(signupId)).thenReturn(Optional.of(ticket));
        when(identityVerificationService.verifyForSignup(ivId)).thenReturn(verified);
        when(identityVerificationTicketRepository.acquireSignupCompletionLock(eq(signupId), eq(ivId), anyString(), eq(Duration.ofSeconds(30))))
            .thenReturn(SignupCompletionLockResult.ACQUIRED);
        when(identityVerificationTicketRepository.isSignupCompletionLockHeldBy(eq(signupId), anyString()))
            .thenReturn(true);
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(77L), anyString(), eq(Duration.ofSeconds(15))))
            .thenReturn(true);
        when(memberRepository.findById(77L)).thenReturn(Optional.of(latestPending));
        when(piiCryptoService.hashCi("raw-ci")).thenReturn("ci-hash");
        when(piiCryptoService.hashPhone("01012345678")).thenReturn("phone-hash");
        when(piiCryptoService.encryptPhone("01012345678")).thenReturn(new byte[] {1, 2, 3});
        when(signupPersistenceService.confirmPendingMember(eq(reservation), eq(agreed), eq(verified), eq("ci-hash"), eq("phone-hash"), any(), eq(FIXED_NOW), eq(Duration.ofDays(7))))
            .thenReturn(new ConfirmedSignup(77L, FIXED_NOW, null));
        when(jwtTokenIssuer.issueOnboardingTokens(eq(77L), anyString(), eq(FIXED_NOW), eq(FIXED_NOW.plus(Duration.ofMinutes(15))), eq(pendingExpiresAt)))
            .thenReturn(onboardingPair);
        when(jwtTokenIssuer.hashRefreshToken("onboarding.rt")).thenReturn("hashed-onboarding-rt");
        when(memberSessionRepository.saveOnboardingSessionIfNotUser(eq(77L), anyString(), eq("hashed-onboarding-rt"), eq(pendingExpiresAt), eq(FIXED_NOW)))
            .thenReturn(true);

        SignupIdentityResponse response = signupService.completeIdentityVerification(signupId, new SignupIdentityRequest(ivId));

        assertThat(response.status()).isEqualTo("PENDING");
        assertThat(response.nextStep()).isEqualTo("ACCOUNT");
        assertThat(response.name()).isEqualTo("홍길동");
        assertThat(response.birthDateMasked()).isEqualTo("2007.12.**");
        assertThat(response.phoneMasked()).isEqualTo("010-****-5678");
        assertThat(response.tokens()).isEqualTo(onboardingPair);
        assertThat(response.resumeLoginId()).isNull();
        verify(memberSessionRepository).saveOnboardingSessionIfNotUser(eq(77L), anyString(), eq("hashed-onboarding-rt"), eq(pendingExpiresAt), eq(FIXED_NOW));
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(77L), anyString());
        verify(signupReservationRepository).saveCompletedSignup(eq(signupId), eq(new CompletedSignupRecord(ivId, 77L, null)), eq(Duration.ofMinutes(10)));
        verify(identityVerificationTicketRepository).consumeSignupTicket(signupId, ivId);
        verify(signupReservationRepository).releaseReservation(signupId, "baro2026");
        verify(identityVerificationTicketRepository).releaseSignupCompletionLock(eq(signupId), anyString());
    }

    @Test
    void 동일_티켓_동시_요청으로_완료_락_획득에_실패하면_세션을_덮어쓰지_않고_503을_던진다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        String ivId = "iv_11112222333344445555666677778888";
        SignupReservation reservation = new SignupReservation("baro2026", "$2a$10$hash", "rt-hash", FIXED_NOW.plus(Duration.ofMinutes(20)));
        AgreedTermsRecord agreed = new AgreedTermsRecord(FIXED_NOW.minusSeconds(10), Map.of(TermsCode.SERVICE, "2026-12-01"));
        IdentityVerificationTicket ticket = new IdentityVerificationTicket(ivId, IdentityVerificationPurpose.SIGNUP, signupId, FIXED_NOW.minusSeconds(10));
        VerifiedIdentity verified = new VerifiedIdentity(ivId, "raw-ci", "홍길동", LocalDate.of(1997, 5, 14), "01012345678", FIXED_NOW.minusSeconds(2));

        when(signupReservationRepository.findCompletedSignup(signupId)).thenReturn(Optional.empty());
        when(signupReservationRepository.findReservation(signupId)).thenReturn(Optional.of(reservation));
        when(signupReservationRepository.findTermsAgreement(signupId)).thenReturn(Optional.of(agreed));
        when(identityVerificationTicketRepository.findSignupTicket(signupId)).thenReturn(Optional.of(ticket));
        when(identityVerificationService.verifyForSignup(ivId)).thenReturn(verified);
        when(identityVerificationTicketRepository.acquireSignupCompletionLock(eq(signupId), eq(ivId), anyString(), any()))
            .thenReturn(SignupCompletionLockResult.LOCKED);

        assertThatThrownBy(() -> signupService.completeIdentityVerification(signupId, new SignupIdentityRequest(ivId)))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        verifyNoInteractions(signupPersistenceService, memberSessionRepository);
    }

    @Test
    void 가입_완료_응답_유실_후_동일_요청으로_재시도하면_유효_PENDING을_복구해_200을_반환한다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        String ivId = "iv_11112222333344445555666677778888";
        Instant memberCreatedAt = FIXED_NOW.minus(Duration.ofMinutes(1));
        Instant pendingExpiresAt = memberCreatedAt.plus(Duration.ofDays(7));
        Member pending = Member.builder()
            .rlnm("홍길동")
            .brdt(LocalDate.of(1997, 5, 14))
            .telnoEnc(new byte[] {9, 9})
            .sttsCd(MemberStatus.PENDING)
            .crtDt(memberCreatedAt)
            .build();
        ReflectionTestUtils.setField(pending, "sn", 77L);
        TokenPair recoveredPair = new TokenPair("recovered.jwt", FIXED_NOW.plus(Duration.ofMinutes(15)), "recovered.rt", pendingExpiresAt);

        when(signupReservationRepository.findCompletedSignup(signupId))
            .thenReturn(Optional.of(new CompletedSignupRecord(ivId, 77L, null)));
        when(identityVerificationTicketRepository.acquireSignupRecoveryLock(eq(signupId), anyString(), eq(Duration.ofSeconds(30))))
            .thenReturn(true);
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(77L), anyString(), eq(Duration.ofSeconds(15))))
            .thenReturn(true);
        when(identityVerificationTicketRepository.isSignupCompletionLockHeldBy(eq(signupId), anyString()))
            .thenReturn(true);
        when(memberRepository.findById(77L)).thenReturn(Optional.of(pending));
        when(piiCryptoService.decryptPhone(new byte[] {9, 9})).thenReturn("01012345678");
        when(jwtTokenIssuer.issueOnboardingTokens(eq(77L), anyString(), eq(FIXED_NOW), eq(FIXED_NOW.plus(Duration.ofMinutes(15))), eq(pendingExpiresAt)))
            .thenReturn(recoveredPair);
        when(jwtTokenIssuer.hashRefreshToken("recovered.rt")).thenReturn("hashed-recovered-rt");
        when(memberSessionRepository.saveOnboardingSessionIfNotUser(eq(77L), anyString(), eq("hashed-recovered-rt"), eq(pendingExpiresAt), eq(FIXED_NOW)))
            .thenReturn(true);

        SignupIdentityResponse response = signupService.completeIdentityVerification(signupId, new SignupIdentityRequest(ivId));

        assertThat(response.status()).isEqualTo("PENDING");
        assertThat(response.nextStep()).isEqualTo("ACCOUNT");
        assertThat(response.phoneMasked()).isEqualTo("010-****-5678");
        assertThat(response.tokens()).isEqualTo(recoveredPair);
        verify(memberSessionRepository).saveOnboardingSessionIfNotUser(eq(77L), anyString(), eq("hashed-recovered-rt"), eq(pendingExpiresAt), eq(FIXED_NOW));
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(77L), anyString());
        verify(identityVerificationTicketRepository).releaseSignupCompletionLock(eq(signupId), anyString());
        verifyNoInteractions(identityVerificationService, signupPersistenceService);
    }

    @Test
    void 복구_요청이_회원_락_안에서_이미_ACTIVE로_전환된_회원을_확인하면_ONBOARDING을_발급하지_않고_410을_던진다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        String ivId = "iv_11112222333344445555666677778888";
        Member active = Member.builder()
            .rlnm("홍길동")
            .brdt(LocalDate.of(1997, 5, 14))
            .telnoEnc(new byte[] {9, 9})
            .sttsCd(MemberStatus.ACTIVE)
            .crtDt(FIXED_NOW.minus(Duration.ofMinutes(1)))
            .build();
        ReflectionTestUtils.setField(active, "sn", 77L);

        when(signupReservationRepository.findCompletedSignup(signupId))
            .thenReturn(Optional.of(new CompletedSignupRecord(ivId, 77L, null)));
        when(identityVerificationTicketRepository.acquireSignupRecoveryLock(eq(signupId), anyString(), eq(Duration.ofSeconds(30))))
            .thenReturn(true);
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(77L), anyString(), eq(Duration.ofSeconds(15))))
            .thenReturn(true);
        when(identityVerificationTicketRepository.isSignupCompletionLockHeldBy(eq(signupId), anyString()))
            .thenReturn(true);
        when(memberRepository.findById(77L)).thenReturn(Optional.of(active));

        assertThatThrownBy(() -> signupService.completeIdentityVerification(signupId, new SignupIdentityRequest(ivId)))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.SIGNUP_EXPIRED);

        verify(memberSessionRepository, never()).saveOnboardingSessionIfNotUser(any(), any(), any(), any(), any());
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(77L), anyString());
        verify(identityVerificationTicketRepository).releaseSignupCompletionLock(eq(signupId), anyString());
    }

    @Test
    void 본인인증_재개_중_회원_락_안에서_회원이_이미_ACTIVE이면_예약과_티켓을_정리하고_DUPLICATE_IDENTITY를_던진다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        String ivId = "iv_11112222333344445555666677778888";
        SignupReservation reservation = new SignupReservation("baro2026", "$2a$10$hash", "rt-hash", FIXED_NOW.plus(Duration.ofMinutes(20)));
        AgreedTermsRecord agreed = new AgreedTermsRecord(FIXED_NOW.minusSeconds(10), Map.of(TermsCode.SERVICE, "2026-12-01"));
        IdentityVerificationTicket ticket = new IdentityVerificationTicket(ivId, IdentityVerificationPurpose.SIGNUP, signupId, FIXED_NOW.minusSeconds(10));
        VerifiedIdentity verified = new VerifiedIdentity(ivId, "raw-ci", "홍길동", LocalDate.of(1997, 5, 14), "01012345678", FIXED_NOW.minusSeconds(2));
        Member activeMember = Member.builder()
            .rlnm("홍길동")
            .brdt(LocalDate.of(1997, 5, 14))
            .sttsCd(MemberStatus.ACTIVE)
            .crtDt(FIXED_NOW.minus(Duration.ofMinutes(5)))
            .build();
        ReflectionTestUtils.setField(activeMember, "sn", 77L);

        when(signupReservationRepository.findCompletedSignup(signupId)).thenReturn(Optional.empty());
        when(signupReservationRepository.findReservation(signupId)).thenReturn(Optional.of(reservation));
        when(signupReservationRepository.findTermsAgreement(signupId)).thenReturn(Optional.of(agreed));
        when(identityVerificationTicketRepository.findSignupTicket(signupId)).thenReturn(Optional.of(ticket));
        when(identityVerificationService.verifyForSignup(ivId)).thenReturn(verified);
        when(identityVerificationTicketRepository.acquireSignupCompletionLock(eq(signupId), eq(ivId), anyString(), any()))
            .thenReturn(SignupCompletionLockResult.ACQUIRED);
        when(piiCryptoService.hashCi("raw-ci")).thenReturn("ci-hash");
        when(piiCryptoService.hashPhone("01012345678")).thenReturn("phone-hash");
        when(piiCryptoService.encryptPhone("01012345678")).thenReturn(new byte[] {1, 2, 3});
        when(signupPersistenceService.confirmPendingMember(eq(reservation), eq(agreed), eq(verified), eq("ci-hash"), eq("phone-hash"), any(), eq(FIXED_NOW), eq(Duration.ofDays(7))))
            .thenReturn(new ConfirmedSignup(77L, FIXED_NOW.minus(Duration.ofMinutes(5)), "oldlogin"));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(77L), anyString(), eq(Duration.ofSeconds(15))))
            .thenReturn(true);
        when(identityVerificationTicketRepository.isSignupCompletionLockHeldBy(eq(signupId), anyString()))
            .thenReturn(true);
        when(memberRepository.findById(77L)).thenReturn(Optional.of(activeMember));
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(77L, CredentialType.LOCAL))
            .thenReturn(Optional.of(MemberCredential.builder().mbrSn(77L).certTypeCd(CredentialType.LOCAL).lgnId("oldlogin").pswdHash("h").build()));

        assertThatThrownBy(() -> signupService.completeIdentityVerification(signupId, new SignupIdentityRequest(ivId)))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.DUPLICATE_IDENTITY);

        verify(memberSessionRepository, never()).saveOnboardingSessionIfNotUser(any(), any(), any(), any(), any());
        verify(identityVerificationTicketRepository).consumeSignupTicket(signupId, ivId);
        verify(signupReservationRepository).releaseReservation(signupId, "baro2026");
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(77L), anyString());
        verify(identityVerificationTicketRepository).releaseSignupCompletionLock(eq(signupId), anyString());
    }

    @Test
    void Valkey에_이미_USER_세션이_존재하면_ONBOARDING으로_덮어쓰지_않고_503을_던진다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        String ivId = "iv_11112222333344445555666677778888";
        SignupReservation reservation = new SignupReservation("baro2026", "$2a$10$hash", "rt-hash", FIXED_NOW.plus(Duration.ofMinutes(20)));
        AgreedTermsRecord agreed = new AgreedTermsRecord(FIXED_NOW.minusSeconds(10), Map.of(TermsCode.SERVICE, "2026-12-01"));
        IdentityVerificationTicket ticket = new IdentityVerificationTicket(ivId, IdentityVerificationPurpose.SIGNUP, signupId, FIXED_NOW.minusSeconds(10));
        VerifiedIdentity verified = new VerifiedIdentity(ivId, "raw-ci", "홍길동", LocalDate.of(1997, 5, 14), "01012345678", FIXED_NOW.minusSeconds(2));
        Instant pendingExpiresAt = FIXED_NOW.plus(Duration.ofDays(7));
        TokenPair onboardingPair = new TokenPair("onboarding.jwt", FIXED_NOW.plus(Duration.ofMinutes(15)), "onboarding.rt", pendingExpiresAt);
        Member pending = Member.builder()
            .rlnm("홍길동")
            .brdt(LocalDate.of(1997, 5, 14))
            .sttsCd(MemberStatus.PENDING)
            .crtDt(FIXED_NOW)
            .build();
        ReflectionTestUtils.setField(pending, "sn", 77L);

        when(signupReservationRepository.findCompletedSignup(signupId)).thenReturn(Optional.empty());
        when(signupReservationRepository.findReservation(signupId)).thenReturn(Optional.of(reservation));
        when(signupReservationRepository.findTermsAgreement(signupId)).thenReturn(Optional.of(agreed));
        when(identityVerificationTicketRepository.findSignupTicket(signupId)).thenReturn(Optional.of(ticket));
        when(identityVerificationService.verifyForSignup(ivId)).thenReturn(verified);
        when(identityVerificationTicketRepository.acquireSignupCompletionLock(eq(signupId), eq(ivId), anyString(), any()))
            .thenReturn(SignupCompletionLockResult.ACQUIRED);
        when(piiCryptoService.hashCi("raw-ci")).thenReturn("ci-hash");
        when(piiCryptoService.hashPhone("01012345678")).thenReturn("phone-hash");
        when(piiCryptoService.encryptPhone("01012345678")).thenReturn(new byte[] {1, 2, 3});
        when(signupPersistenceService.confirmPendingMember(eq(reservation), eq(agreed), eq(verified), eq("ci-hash"), eq("phone-hash"), any(), eq(FIXED_NOW), eq(Duration.ofDays(7))))
            .thenReturn(new ConfirmedSignup(77L, FIXED_NOW, null));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(77L), anyString(), eq(Duration.ofSeconds(15))))
            .thenReturn(true);
        when(identityVerificationTicketRepository.isSignupCompletionLockHeldBy(eq(signupId), anyString()))
            .thenReturn(true);
        when(memberRepository.findById(77L)).thenReturn(Optional.of(pending));
        when(jwtTokenIssuer.issueOnboardingTokens(eq(77L), anyString(), eq(FIXED_NOW), eq(FIXED_NOW.plus(Duration.ofMinutes(15))), eq(pendingExpiresAt)))
            .thenReturn(onboardingPair);
        when(jwtTokenIssuer.hashRefreshToken("onboarding.rt")).thenReturn("hashed-onboarding-rt");
        when(memberSessionRepository.saveOnboardingSessionIfNotUser(eq(77L), anyString(), eq("hashed-onboarding-rt"), eq(pendingExpiresAt), eq(FIXED_NOW)))
            .thenReturn(false);

        assertThatThrownBy(() -> signupService.completeIdentityVerification(signupId, new SignupIdentityRequest(ivId)))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(77L), anyString());
        verify(identityVerificationTicketRepository).releaseSignupCompletionLock(eq(signupId), anyString());
    }

    @Test
    void 완료_복구_요청이_동시에_겹치면_락_실패로_503을_던지고_세션을_덮어쓰지_않는다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        String ivId = "iv_11112222333344445555666677778888";

        when(signupReservationRepository.findCompletedSignup(signupId))
            .thenReturn(Optional.of(new CompletedSignupRecord(ivId, 77L, null)));
        when(identityVerificationTicketRepository.acquireSignupRecoveryLock(eq(signupId), anyString(), eq(Duration.ofSeconds(30))))
            .thenReturn(false);

        assertThatThrownBy(() -> signupService.completeIdentityVerification(signupId, new SignupIdentityRequest(ivId)))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        verifyNoInteractions(memberRepository, memberSessionRepository);
    }

    @Test
    void 세션_저장_직전_완료_락이_만료되었으면_세션을_저장하지_않고_503을_던진다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        String ivId = "iv_11112222333344445555666677778888";
        SignupReservation reservation = new SignupReservation("baro2026", "$2a$10$hash", "rt-hash", FIXED_NOW.plus(Duration.ofMinutes(20)));
        AgreedTermsRecord agreed = new AgreedTermsRecord(FIXED_NOW.minusSeconds(10), Map.of(TermsCode.SERVICE, "2026-12-01"));
        IdentityVerificationTicket ticket = new IdentityVerificationTicket(ivId, IdentityVerificationPurpose.SIGNUP, signupId, FIXED_NOW.minusSeconds(10));
        VerifiedIdentity verified = new VerifiedIdentity(ivId, "raw-ci", "홍길동", LocalDate.of(1997, 5, 14), "01012345678", FIXED_NOW.minusSeconds(2));

        when(signupReservationRepository.findCompletedSignup(signupId)).thenReturn(Optional.empty());
        when(signupReservationRepository.findReservation(signupId)).thenReturn(Optional.of(reservation));
        when(signupReservationRepository.findTermsAgreement(signupId)).thenReturn(Optional.of(agreed));
        when(identityVerificationTicketRepository.findSignupTicket(signupId)).thenReturn(Optional.of(ticket));
        when(identityVerificationService.verifyForSignup(ivId)).thenReturn(verified);
        when(identityVerificationTicketRepository.acquireSignupCompletionLock(eq(signupId), eq(ivId), anyString(), any()))
            .thenReturn(SignupCompletionLockResult.ACQUIRED);
        when(piiCryptoService.hashCi("raw-ci")).thenReturn("ci-hash");
        when(piiCryptoService.hashPhone("01012345678")).thenReturn("phone-hash");
        when(piiCryptoService.encryptPhone("01012345678")).thenReturn(new byte[] {1, 2, 3});
        when(signupPersistenceService.confirmPendingMember(eq(reservation), eq(agreed), eq(verified), eq("ci-hash"), eq("phone-hash"), any(), eq(FIXED_NOW), eq(Duration.ofDays(7))))
            .thenReturn(new ConfirmedSignup(77L, FIXED_NOW, null));
        when(memberSessionRepository.acquireMemberLifecycleLock(eq(77L), anyString(), eq(Duration.ofSeconds(15))))
            .thenReturn(true);
        when(identityVerificationTicketRepository.isSignupCompletionLockHeldBy(eq(signupId), anyString()))
            .thenReturn(false);

        assertThatThrownBy(() -> signupService.completeIdentityVerification(signupId, new SignupIdentityRequest(ivId)))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        verify(memberSessionRepository, never()).saveOnboardingSessionIfNotUser(any(), any(), any(), any(), any());
        verify(memberSessionRepository).releaseMemberLifecycleLock(eq(77L), anyString());
        verify(identityVerificationTicketRepository).releaseSignupCompletionLock(eq(signupId), anyString());
    }

    @Test
    void 충돌_재판정에서_DUPLICATE_IDENTITY가_발생해도_티켓과_가입_예약을_정리한다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        String ivId = "iv_11112222333344445555666677778888";
        SignupReservation reservation = new SignupReservation("baro2026", "$2a$10$hash", "rt-hash", FIXED_NOW.plus(Duration.ofMinutes(20)));
        AgreedTermsRecord agreed = new AgreedTermsRecord(FIXED_NOW.minusSeconds(10), Map.of(TermsCode.SERVICE, "2026-12-01"));
        IdentityVerificationTicket ticket = new IdentityVerificationTicket(ivId, IdentityVerificationPurpose.SIGNUP, signupId, FIXED_NOW.minusSeconds(10));
        VerifiedIdentity verified = new VerifiedIdentity(ivId, "raw-ci", "홍길동", LocalDate.of(1997, 5, 14), "01012345678", FIXED_NOW.minusSeconds(2));

        when(signupReservationRepository.findCompletedSignup(signupId)).thenReturn(Optional.empty());
        when(signupReservationRepository.findReservation(signupId)).thenReturn(Optional.of(reservation));
        when(signupReservationRepository.findTermsAgreement(signupId)).thenReturn(Optional.of(agreed));
        when(identityVerificationTicketRepository.findSignupTicket(signupId)).thenReturn(Optional.of(ticket));
        when(identityVerificationService.verifyForSignup(ivId)).thenReturn(verified);
        when(identityVerificationTicketRepository.acquireSignupCompletionLock(eq(signupId), eq(ivId), anyString(), any()))
            .thenReturn(SignupCompletionLockResult.ACQUIRED);
        when(piiCryptoService.hashCi("raw-ci")).thenReturn("ci-hash");
        when(piiCryptoService.hashPhone("01012345678")).thenReturn("phone-hash");
        when(piiCryptoService.encryptPhone("01012345678")).thenReturn(new byte[] {1, 2, 3});
        when(signupPersistenceService.confirmPendingMember(any(), any(), any(), any(), any(), any(), any(), any()))
            .thenThrow(new DataIntegrityViolationException("uk_telno_hash"));
        when(signupPersistenceService.resolveConflictAfterIntegrityViolation("ci-hash", "phone-hash", "baro2026", FIXED_NOW, Duration.ofDays(7)))
            .thenThrow(new BusinessException(UserErrorCode.DUPLICATE_IDENTITY));

        assertThatThrownBy(() -> signupService.completeIdentityVerification(signupId, new SignupIdentityRequest(ivId)))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.DUPLICATE_IDENTITY);

        verify(identityVerificationTicketRepository).consumeSignupTicket(signupId, ivId);
        verify(signupReservationRepository).releaseReservation(signupId, "baro2026");
        verify(identityVerificationTicketRepository).releaseSignupCompletionLock(eq(signupId), anyString());
    }

    @Test
    void PENDING_잔여_기한이_1초_미만으로_임박하면_조기_만료나_토큰_연장_없이_410_SIGNUP_EXPIRED를_던진다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        String ivId = "iv_11112222333344445555666677778888";
        SignupReservation reservation = new SignupReservation("baro2026", "$2a$10$hash", "rt-hash", FIXED_NOW.plus(Duration.ofMinutes(20)));
        AgreedTermsRecord agreed = new AgreedTermsRecord(FIXED_NOW.minusSeconds(10), Map.of(TermsCode.SERVICE, "2026-12-01"));
        IdentityVerificationTicket ticket = new IdentityVerificationTicket(ivId, IdentityVerificationPurpose.SIGNUP, signupId, FIXED_NOW.minusSeconds(10));
        VerifiedIdentity verified = new VerifiedIdentity(ivId, "raw-ci", "홍길동", LocalDate.of(1997, 5, 14), "01012345678", FIXED_NOW.minusSeconds(2));
        Instant almostExpiredCreatedAt = FIXED_NOW.minus(Duration.ofDays(7)).plusMillis(500);

        when(signupReservationRepository.findCompletedSignup(signupId)).thenReturn(Optional.empty());
        when(signupReservationRepository.findReservation(signupId)).thenReturn(Optional.of(reservation));
        when(signupReservationRepository.findTermsAgreement(signupId)).thenReturn(Optional.of(agreed));
        when(identityVerificationTicketRepository.findSignupTicket(signupId)).thenReturn(Optional.of(ticket));
        when(identityVerificationService.verifyForSignup(ivId)).thenReturn(verified);
        when(identityVerificationTicketRepository.acquireSignupCompletionLock(eq(signupId), eq(ivId), anyString(), any()))
            .thenReturn(SignupCompletionLockResult.ACQUIRED);
        when(piiCryptoService.hashCi("raw-ci")).thenReturn("ci-hash");
        when(piiCryptoService.hashPhone("01012345678")).thenReturn("phone-hash");
        when(piiCryptoService.encryptPhone("01012345678")).thenReturn(new byte[] {1, 2, 3});
        when(signupPersistenceService.confirmPendingMember(eq(reservation), eq(agreed), eq(verified), eq("ci-hash"), eq("phone-hash"), any(), eq(FIXED_NOW), eq(Duration.ofDays(7))))
            .thenReturn(new ConfirmedSignup(22L, almostExpiredCreatedAt, "oldlogin"));

        assertThatThrownBy(() -> signupService.completeIdentityVerification(signupId, new SignupIdentityRequest(ivId)))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.SIGNUP_EXPIRED);

        verifyNoInteractions(memberSessionRepository);
        verify(identityVerificationTicketRepository).releaseSignupCompletionLock(eq(signupId), anyString());
    }

    @Test
    void KST_기준_만_19세_미만이면_422_UNDERAGE를_던지고_임시_예약과_티켓을_해제한다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        String ivId = "iv_11112222333344445555666677778888";
        SignupReservation reservation = new SignupReservation("baro2026", "$2a$10$hash", "rt-hash", FIXED_NOW.plus(Duration.ofMinutes(20)));
        AgreedTermsRecord agreed = new AgreedTermsRecord(FIXED_NOW.minusSeconds(10), Map.of(TermsCode.SERVICE, "2026-12-01"));
        IdentityVerificationTicket ticket = new IdentityVerificationTicket(ivId, IdentityVerificationPurpose.SIGNUP, signupId, FIXED_NOW.minusSeconds(10));
        // 2007-12-19 출생은 KST 2026-12-18 기준 만 19세 하루 전(미성년)
        VerifiedIdentity underage = new VerifiedIdentity(ivId, "raw-ci", "김미성", LocalDate.of(2007, 12, 19), "01012345678", FIXED_NOW.minusSeconds(2));

        when(signupReservationRepository.findCompletedSignup(signupId)).thenReturn(Optional.empty());
        when(signupReservationRepository.findReservation(signupId)).thenReturn(Optional.of(reservation));
        when(signupReservationRepository.findTermsAgreement(signupId)).thenReturn(Optional.of(agreed));
        when(identityVerificationTicketRepository.findSignupTicket(signupId)).thenReturn(Optional.of(ticket));
        when(identityVerificationService.verifyForSignup(ivId)).thenReturn(underage);
        when(identityVerificationTicketRepository.acquireSignupCompletionLock(eq(signupId), eq(ivId), anyString(), any()))
            .thenReturn(SignupCompletionLockResult.ACQUIRED);

        assertThatThrownBy(() -> signupService.completeIdentityVerification(signupId, new SignupIdentityRequest(ivId)))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.UNDERAGE);

        verify(identityVerificationTicketRepository).consumeSignupTicket(signupId, ivId);
        verify(signupReservationRepository).releaseReservation(signupId, "baro2026");
        verify(identityVerificationTicketRepository).releaseSignupCompletionLock(eq(signupId), anyString());
        verifyNoInteractions(signupPersistenceService, memberSessionRepository);
    }

    @Test
    void 포트원_일시_장애_503이면_예약과_티켓을_소비하지_않고_유지한다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        String ivId = "iv_11112222333344445555666677778888";
        SignupReservation reservation = new SignupReservation("baro2026", "$2a$10$hash", "rt-hash", FIXED_NOW.plus(Duration.ofMinutes(20)));
        AgreedTermsRecord agreed = new AgreedTermsRecord(FIXED_NOW.minusSeconds(10), Map.of(TermsCode.SERVICE, "2026-12-01"));
        IdentityVerificationTicket ticket = new IdentityVerificationTicket(ivId, IdentityVerificationPurpose.SIGNUP, signupId, FIXED_NOW.minusSeconds(10));

        when(signupReservationRepository.findCompletedSignup(signupId)).thenReturn(Optional.empty());
        when(signupReservationRepository.findReservation(signupId)).thenReturn(Optional.of(reservation));
        when(signupReservationRepository.findTermsAgreement(signupId)).thenReturn(Optional.of(agreed));
        when(identityVerificationTicketRepository.findSignupTicket(signupId)).thenReturn(Optional.of(ticket));
        when(identityVerificationService.verifyForSignup(ivId)).thenThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        assertThatThrownBy(() -> signupService.completeIdentityVerification(signupId, new SignupIdentityRequest(ivId)))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        verifyNoInteractions(signupPersistenceService, memberSessionRepository);
    }

    @Test
    void 발급된_티켓_ID와_요청_ID가_다르면_포트원_호출_없이_422_IDENTITY_NOT_VERIFIED를_던진다() {
        String signupId = "11111111-2222-3333-4444-555555555555";
        SignupReservation reservation = new SignupReservation("baro2026", "$2a$10$hash", "rt-hash", FIXED_NOW.plus(Duration.ofMinutes(20)));
        AgreedTermsRecord agreed = new AgreedTermsRecord(FIXED_NOW.minusSeconds(10), Map.of(TermsCode.SERVICE, "2026-12-01"));
        IdentityVerificationTicket ticket = new IdentityVerificationTicket("iv_real", IdentityVerificationPurpose.SIGNUP, signupId, FIXED_NOW.minusSeconds(10));

        when(signupReservationRepository.findCompletedSignup(signupId)).thenReturn(Optional.empty());
        when(signupReservationRepository.findReservation(signupId)).thenReturn(Optional.of(reservation));
        when(signupReservationRepository.findTermsAgreement(signupId)).thenReturn(Optional.of(agreed));
        when(identityVerificationTicketRepository.findSignupTicket(signupId)).thenReturn(Optional.of(ticket));

        assertThatThrownBy(() -> signupService.completeIdentityVerification(signupId, new SignupIdentityRequest("iv_forged")))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.IDENTITY_NOT_VERIFIED);

        verifyNoInteractions(identityVerificationService, signupPersistenceService, memberSessionRepository);
    }

    private static TermsAgreementRequest validSignupTermsRequest() {
        return new TermsAgreementRequest(List.of(
            new AgreementItem("terms-service", TermsCatalog.CURRENT_VERSION, true),
            new AgreementItem("terms-privacy", TermsCatalog.CURRENT_VERSION, true),
            new AgreementItem("terms-esign", TermsCatalog.CURRENT_VERSION, true)
        ));
    }
}
