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
import com.br.user.dto.LoginRequest;
import com.br.user.dto.LoginResponse;
import com.br.user.dto.TokenPair;
import com.br.user.entity.CredentialType;
import com.br.user.entity.MemberCredential;
import com.br.user.repository.LoginFailureRepository;
import com.br.user.repository.MemberCredentialRepository;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("API-USR-11 일반 로그인 인증 서비스 단위 테스트")
class AuthServiceTest {

    @Mock
    private MemberCredentialRepository memberCredentialRepository;
    @Mock
    private LoginFailureRepository loginFailureRepository;
    @Mock
    private PiiCryptoService piiCryptoService;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private LoginSessionService loginSessionService;

    private AuthService authService;

    @BeforeEach
    void setUp() {
        authService = new AuthService(
            memberCredentialRepository,
            loginFailureRepository,
            piiCryptoService,
            passwordEncoder,
            loginSessionService
        );
    }

    @Test
    void 정상_로그인시_자격증명_ID_기준으로_선점하고_성공_후_카운터를_초기화한다() {
        MemberCredential credential = buildCredential(99L, 10L, "baro2026");

        TokenPair pair = new TokenPair("at", Instant.now().plusSeconds(900), "rt", Instant.now().plusSeconds(86400));
        LoginResponse expected = new LoginResponse(pair, "ACTIVE", "NONE", false);

        when(memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, "baro2026"))
            .thenReturn(Optional.of(credential));
        when(loginFailureRepository.reserveAttempt("cred:99", AuthService.MAX_LOGIN_FAILURES, AuthService.LOGIN_FAILURE_WINDOW))
            .thenReturn(1L);
        when(passwordEncoder.matches("password1!", "bcrypt-hash")).thenReturn(true);
        when(loginSessionService.issueSession(10L, 99L, "dev-1", true)).thenReturn(expected);

        LoginResponse response = authService.login(new LoginRequest("  baro2026  ", "password1!"), "dev-1");

        assertThat(response).isEqualTo(expected);
        verify(loginFailureRepository).clearFailures("cred:99");
        verify(loginSessionService).issueSession(10L, 99L, "dev-1", true);
    }

    @Test
    void 대소문자가_다른_입력이라도_같은_자격증명_ID_카운터를_공유한다() {
        MemberCredential credential = buildCredential(99L, 10L, "baro2026");
        when(memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, "BARO2026"))
            .thenReturn(Optional.of(credential));
        when(loginFailureRepository.reserveAttempt("cred:99", AuthService.MAX_LOGIN_FAILURES, AuthService.LOGIN_FAILURE_WINDOW))
            .thenReturn(2L);
        when(passwordEncoder.matches("wrong!", "bcrypt-hash")).thenReturn(false);

        assertThatThrownBy(() -> authService.login(new LoginRequest("BARO2026", "wrong!"), "dev-1"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.LOGIN_FAILED);

        verify(loginFailureRepository).reserveAttempt("cred:99", AuthService.MAX_LOGIN_FAILURES, AuthService.LOGIN_FAILURE_WINDOW);
    }

    @Test
    void 미존재_아이디도_소문자_HMAC_카운터와_더미_BCrypt_검증_후_401_LOGIN_FAILED를_던진다() {
        when(memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, "Unknown"))
            .thenReturn(Optional.empty());
        when(piiCryptoService.hmacSha256Hex("unknown")).thenReturn("hmac-unknown");
        when(loginFailureRepository.reserveAttempt("id:hmac-unknown", AuthService.MAX_LOGIN_FAILURES, AuthService.LOGIN_FAILURE_WINDOW))
            .thenReturn(1L);

        assertThatThrownBy(() -> authService.login(new LoginRequest("Unknown", "password1!"), "dev-1"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.LOGIN_FAILED);

        verify(passwordEncoder).matches(eq("password1!"), anyString());
        verify(loginSessionService, never()).issueSession(any(), any(), any(), eq(true));
    }

    @Test
    void 다섯번째_시도에서_비밀번호가_틀리면_429_RATE_LIMITED를_던진다() {
        MemberCredential credential = buildCredential(99L, 10L, "baro2026");
        when(memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, "baro2026"))
            .thenReturn(Optional.of(credential));
        when(loginFailureRepository.reserveAttempt("cred:99", AuthService.MAX_LOGIN_FAILURES, AuthService.LOGIN_FAILURE_WINDOW))
            .thenReturn(5L);
        when(passwordEncoder.matches("wrong!", "bcrypt-hash")).thenReturn(false);

        assertThatThrownBy(() -> authService.login(new LoginRequest("baro2026", "wrong!"), "dev-1"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.RATE_LIMITED);
    }

    @Test
    void 이미_실패_임계치에_도달한_계정은_BCrypt_호출_없이_즉시_429_RATE_LIMITED로_차단한다() {
        MemberCredential credential = buildCredential(99L, 10L, "baro2026");
        when(memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, "baro2026"))
            .thenReturn(Optional.of(credential));
        when(loginFailureRepository.reserveAttempt("cred:99", AuthService.MAX_LOGIN_FAILURES, AuthService.LOGIN_FAILURE_WINDOW))
            .thenReturn(-1L);

        assertThatThrownBy(() -> authService.login(new LoginRequest("baro2026", "password1!"), "dev-1"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.RATE_LIMITED);

        verify(passwordEncoder, never()).matches(any(), any());
    }

    @Test
    void UTF8_72바이트를_초과하는_비밀번호는_BCrypt_호출_없이_실패_처리한다() {
        MemberCredential credential = buildCredential(99L, 10L, "baro2026");
        String over72Bytes = "a".repeat(73);
        when(memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, "baro2026"))
            .thenReturn(Optional.of(credential));
        when(loginFailureRepository.reserveAttempt("cred:99", AuthService.MAX_LOGIN_FAILURES, AuthService.LOGIN_FAILURE_WINDOW))
            .thenReturn(1L);

        assertThatThrownBy(() -> authService.login(new LoginRequest("baro2026", over72Bytes), "dev-1"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.LOGIN_FAILED);

        verify(passwordEncoder, never()).matches(any(), any());
    }

    private static MemberCredential buildCredential(Long sn, Long mbrSn, String loginId) {
        MemberCredential credential = MemberCredential.builder()
            .mbrSn(mbrSn)
            .certTypeCd(CredentialType.LOCAL)
            .lgnId(loginId)
            .pswdHash("bcrypt-hash")
            .build();
        ReflectionTestUtils.setField(credential, "sn", sn);
        return credential;
    }
}
