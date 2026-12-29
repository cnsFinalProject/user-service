package com.br.user.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.GlobalExceptionHandler;
import com.br.common.web.CommonWebConfig;
import com.br.user.dto.FindLoginIdResponse;
import com.br.user.dto.KakaoLoginRequest;
import com.br.user.dto.LoginResponse;
import com.br.user.dto.TokenPair;
import com.br.user.dto.TokenRefreshRequest;
import com.br.user.dto.TokenRefreshResponse;
import com.br.user.event.UserLoggedOutEventPublisher;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.service.AccountRecoveryService;
import com.br.user.service.AuthService;
import com.br.user.service.KakaoLoginService;
import com.br.user.service.LogoutService;
import com.br.user.service.TokenRefreshService;
import com.br.user.service.UserErrorCode;
import java.time.Instant;
import java.time.Clock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest(AuthController.class)
@Import({GlobalExceptionHandler.class, CommonWebConfig.class, LogoutService.class})
@DisplayName("로그인·토큰 재발급·로그아웃 컨트롤러 검증")
class AuthControllerTest {

    private static final String VALID_BODY = """
        {
          "loginId": "baro2026",
          "password": "password1!"
        }
        """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuthService authService;
    @MockitoBean
    private KakaoLoginService kakaoLoginService;
    @MockitoBean
    private TokenRefreshService tokenRefreshService;
    @MockitoBean
    private AccountRecoveryService accountRecoveryService;
    @MockitoBean
    private MemberSessionRepository sessions;
    @MockitoBean
    private UserLoggedOutEventPublisher eventPublisher;
    @MockitoBean
    private Clock clock;

    private static final Instant NOW = Instant.parse("2026-12-23T01:00:00Z");

    @Test
    void 카카오_로그인은_기기와_인가_정보를_전달하고_공통_로그인_응답을_반환한다() throws Exception {
        var request = new KakaoLoginRequest("mock-kakao-code", "https://app.example/callback");
        var tokens = new TokenPair("test-at", NOW.plusSeconds(900), "test-rt", NOW.plusSeconds(1209600));
        when(kakaoLoginService.login(request, "device-a"))
            .thenReturn(new LoginResponse(tokens, "ACTIVE", "NONE", true));

        mockMvc.perform(post("/api/v1/auth/kakao/login")
                .header("X-Device-Id", "device-a")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"authorizationCode":"mock-kakao-code","redirectUri":"https://app.example/callback"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokens.accessToken").value("test-at"))
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.nextStep").value("NONE"))
            .andExpect(jsonPath("$.replacedOtherDevice").value(true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "relative", " https://app.example", "https://app.example/abc def", "https://app.example/\\n"})
    void 카카오_리다이렉트_주소가_잘못되면_보정하지_않고_거절한다(String uri) throws Exception {
        mockMvc.perform(post("/api/v1/auth/kakao/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"authorizationCode":"mock-kakao-code","redirectUri":"%s"}
                    """.formatted(uri)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
            .andExpect(jsonPath("$.fieldErrors[0].field").value("redirectUri"));
        verifyNoInteractions(kakaoLoginService);
    }

    @Test
    void 기기_헤더가_없어도_카카오_미연동은_404다() throws Exception {
        when(kakaoLoginService.login(any(), eq(null)))
            .thenThrow(new BusinessException(UserErrorCode.KAKAO_NOT_LINKED));
        mockMvc.perform(post("/api/v1/auth/kakao/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"authorizationCode":"mock-kakao-code","redirectUri":"app://callback"}
                    """))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("KAKAO_NOT_LINKED"));
    }

    @Test
    void 인증_헤더_없이_리프레시_토큰으로_재발급한다() throws Exception {
        TokenPair tokens = new TokenPair("new-at", NOW.plusSeconds(900), "new-rt", NOW.plusSeconds(1209600));
        when(tokenRefreshService.refresh(new TokenRefreshRequest("old-rt"))).thenReturn(new TokenRefreshResponse(tokens));
        mockMvc.perform(refreshRequest())
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokens.accessToken").value("new-at"))
            .andExpect(jsonPath("$.tokens.refreshToken").value("new-rt"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"refreshToken\":\" \"}"})
    void 리프레시_토큰을_입력하지_않으면_400을_반환한다(String body) throws Exception {
        mockMvc.perform(post("/api/v1/auth/token/refresh").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verifyNoInteractions(tokenRefreshService);
    }

    @ParameterizedTest
    @CsvSource({
        "401, UNAUTHENTICATED", "401, SESSION_REPLACED", "403, ACCOUNT_WITHDRAWN",
        "403, ACCOUNT_SUSPENDED", "410, SIGNUP_EXPIRED", "503, UPSTREAM_UNAVAILABLE"
    })
    void 재발급_실패는_명세의_상태와_오류를_반환한다(int httpStatus, String code) throws Exception {
        var error = httpStatus == 403 || httpStatus == 410 ? UserErrorCode.valueOf(code) : CommonErrorCode.valueOf(code);
        when(tokenRefreshService.refresh(any())).thenThrow(new BusinessException(error));
        mockMvc.perform(refreshRequest())
            .andExpect(status().is(httpStatus))
            .andExpect(jsonPath("$.code").value(code));
    }

    @Test
    void 현재_세션을_로그아웃하면_204와_함께_이벤트를_한_번_발행한다() throws Exception {
        when(sessions.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);
        when(sessions.deleteSessionIfSidMatches(42L, "sid")).thenReturn(true, false);
        when(clock.instant()).thenReturn(NOW);
        mockMvc.perform(logoutRequest("sid")).andExpect(status().isNoContent()).andExpect(content().string(""));
        mockMvc.perform(logoutRequest("sid")).andExpect(status().isNoContent());
        verify(eventPublisher).publishUserLoggedOut(42L, "sid", "device", NOW);
    }

    @Test
    void 다른_세션이거나_이미_로그아웃했으면_이벤트_없이_204를_반환한다() throws Exception {
        when(sessions.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);
        mockMvc.perform(logoutRequest("sid")).andExpect(status().isNoContent());
        verify(sessions).deleteSessionIfSidMatches(42L, "sid");
        verifyNoInteractions(eventPublisher);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void 세션_ID가_없거나_공백이면_401을_반환한다(String sessionId) throws Exception {
        mockMvc.perform(logoutRequest(sessionId))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        verifyNoInteractions(sessions, eventPublisher);
    }

    @Test
    void 로그아웃_인증_헤더가_없으면_401을_반환한다() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout").header("X-Session-Id", "sid"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        verifyNoInteractions(sessions, eventPublisher);
    }

    @Test
    void 로그아웃_저장소_장애는_503을_반환한다() throws Exception {
        when(sessions.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);
        when(sessions.deleteSessionIfSidMatches(42L, "sid")).thenThrow(new RedisConnectionFailureException("연결 실패"));
        mockMvc.perform(logoutRequest("sid"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void 로그아웃_이벤트_발행이_실패해도_세션을_삭제했다면_204를_반환한다() throws Exception {
        when(sessions.acquireMemberLifecycleLock(eq(42L), anyString(), any())).thenReturn(true);
        when(sessions.deleteSessionIfSidMatches(42L, "sid")).thenReturn(true);
        when(clock.instant()).thenReturn(NOW);
        doThrow(new IllegalStateException("발행 실패")).when(eventPublisher).publishUserLoggedOut(42L, "sid", "device", NOW);
        mockMvc.perform(logoutRequest("sid")).andExpect(status().isNoContent());
    }

    private MockHttpServletRequestBuilder refreshRequest() {
        return post("/api/v1/auth/token/refresh").contentType(MediaType.APPLICATION_JSON)
            .content("{\"refreshToken\":\"old-rt\"}");
    }

    private MockHttpServletRequestBuilder logoutRequest(String sessionId) {
        var request = post("/api/v1/auth/logout")
            .header("X-User-Id", "42")
            .header("X-User-Role", "USER")
            .header("X-Device-Id", " device ");
        if (sessionId != null) {
            request.header("X-Session-Id", sessionId);
        }
        return request;
    }

    @Test
    void 일반_로그인_성공시_200_OK와_LoginResponse를_반환한다() throws Exception {
        TokenPair pair = new TokenPair(
            "user.jwt",
            Instant.parse("2026-12-23T01:15:00Z"),
            "user.rt",
            Instant.parse("2027-01-06T01:00:00Z")
        );
        when(authService.login(any(), eq("dev-1")))
            .thenReturn(new LoginResponse(pair, "ACTIVE", "NONE", true));

        mockMvc.perform(post("/api/v1/auth/login")
                .header("X-Device-Id", "dev-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.nextStep").value("NONE"))
            .andExpect(jsonPath("$.replacedOtherDevice").value(true))
            .andExpect(jsonPath("$.tokens.accessToken").value("user.jwt"))
            .andExpect(jsonPath("$.tokens.refreshToken").value("user.rt"));
    }

    @Test
    void 필수_입력_누락시_400_VALIDATION_FAILED를_반환한다() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"loginId": "", "password": ""}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void 아이디_또는_비밀번호_불일치시_401_LOGIN_FAILED를_반환한다() throws Exception {
        when(authService.login(any(), any()))
            .thenThrow(new BusinessException(UserErrorCode.LOGIN_FAILED));

        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("LOGIN_FAILED"));
    }

    @Test
    void 탈퇴_계정_로그인시_403_ACCOUNT_WITHDRAWN을_반환한다() throws Exception {
        when(authService.login(any(), any()))
            .thenThrow(new BusinessException(UserErrorCode.ACCOUNT_WITHDRAWN));

        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ACCOUNT_WITHDRAWN"));
    }

    @Test
    void 정지_계정_로그인시_403_ACCOUNT_SUSPENDED를_반환한다() throws Exception {
        when(authService.login(any(), any()))
            .thenThrow(new BusinessException(UserErrorCode.ACCOUNT_SUSPENDED));

        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ACCOUNT_SUSPENDED"));
    }

    @Test
    void 만료된_PENDING_계정_로그인시_410_SIGNUP_EXPIRED를_반환한다() throws Exception {
        when(authService.login(any(), any()))
            .thenThrow(new BusinessException(UserErrorCode.SIGNUP_EXPIRED));

        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isGone())
            .andExpect(jsonPath("$.code").value("SIGNUP_EXPIRED"));
    }

    @Test
    void 실패_횟수_초과시_429_RATE_LIMITED를_반환한다() throws Exception {
        when(authService.login(any(), any()))
            .thenThrow(new BusinessException(CommonErrorCode.RATE_LIMITED));

        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isTooManyRequests())
            .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    @Test
    void 아이디_찾기_성공시_200_OK와_마스킹_아이디_가입일_재설정_토큰을_반환한다() throws Exception {
        Instant joinedAt = Instant.parse("2026-12-10T01:00:00Z");
        when(accountRecoveryService.findLoginId(any()))
            .thenReturn(new FindLoginIdResponse("ba******", joinedAt, "vt_reset_token"));

        mockMvc.perform(post("/api/v1/auth/find-login-id")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"verificationToken": "vt_find_token"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.maskedLoginId").value("ba******"))
            .andExpect(jsonPath("$.createdAt").value("2026-12-10T01:00:00Z"))
            .andExpect(jsonPath("$.passwordResetToken").value("vt_reset_token"));
    }

    @Test
    void 아이디_찾기_확인_토큰_누락시_400_VALIDATION_FAILED를_반환한다() throws Exception {
        mockMvc.perform(post("/api/v1/auth/find-login-id")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"verificationToken": " "}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verifyNoInteractions(accountRecoveryService);
    }

    @Test
    void 아이디_찾기_계정_미존재시_404_ACCOUNT_NOT_FOUND를_반환한다() throws Exception {
        when(accountRecoveryService.findLoginId(any()))
            .thenThrow(new BusinessException(UserErrorCode.ACCOUNT_NOT_FOUND));

        mockMvc.perform(post("/api/v1/auth/find-login-id")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"verificationToken": "vt_find_token"}
                    """))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void 비밀번호_재설정_성공시_204_NO_CONTENT를_반환한다() throws Exception {
        mockMvc.perform(post("/api/v1/auth/password/reset")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "verificationToken": "vt_reset_token",
                      "newPassword": "NewPassword1!",
                      "newPasswordConfirm": "NewPassword1!"
                    }
                    """))
            .andExpect(status().isNoContent())
            .andExpect(content().string(""));
        verify(accountRecoveryService).resetPassword(any());
    }

    @Test
    void 비밀번호_재설정_필수값_누락시_400_VALIDATION_FAILED를_반환한다() throws Exception {
        mockMvc.perform(post("/api/v1/auth/password/reset")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"verificationToken": "vt_reset_token", "newPassword": "", "newPasswordConfirm": ""}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verifyNoInteractions(accountRecoveryService);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "VERIFICATION_TOKEN_INVALID",
        "PASSWORD_POLICY",
        "PASSWORD_CONFIRM_MISMATCH",
        "PASSWORD_SAME_AS_BEFORE"
    })
    void 비밀번호_재설정_422_업무_오류를_명세_코드로_반환한다(String errorCode) throws Exception {
        doThrow(new BusinessException(UserErrorCode.valueOf(errorCode)))
            .when(accountRecoveryService).resetPassword(any());

        mockMvc.perform(post("/api/v1/auth/password/reset")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "verificationToken": "vt_reset_token",
                      "newPassword": "NewPassword1!",
                      "newPasswordConfirm": "NewPassword1!"
                    }
                    """))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value(errorCode));
    }
}
