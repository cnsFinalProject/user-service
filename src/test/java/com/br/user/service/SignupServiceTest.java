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
import com.br.user.dto.LoginIdAvailabilityResponse;
import com.br.user.dto.SignupStartRequest;
import com.br.user.dto.SignupStartResponse;
import com.br.user.dto.TokenPair;
import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.SignupReservationRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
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
    private MemberRepository memberRepository;

    @Mock
    private MemberCredentialRepository memberCredentialRepository;

    @Mock
    private SignupReservationRepository signupReservationRepository;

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
            memberRepository,
            memberCredentialRepository,
            signupReservationRepository,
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
        verifyNoInteractions(signupReservationRepository);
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
            memberRepository,
            memberCredentialRepository,
            signupReservationRepository,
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
            memberRepository,
            memberCredentialRepository,
            signupReservationRepository,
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
}
