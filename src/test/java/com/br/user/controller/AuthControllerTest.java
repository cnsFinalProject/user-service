package com.br.user.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.GlobalExceptionHandler;
import com.br.user.dto.LoginResponse;
import com.br.user.dto.TokenPair;
import com.br.user.service.AuthService;
import com.br.user.service.UserErrorCode;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(AuthController.class)
@Import(GlobalExceptionHandler.class)
@DisplayName("API-USR-11 일반 로그인 컨트롤러 검증 테스트")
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
}
