package com.br.user.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.GlobalExceptionHandler;
import com.br.user.dto.IdentityVerificationTokenResponse;
import com.br.user.service.IdentityVerificationTokenService;
import com.br.user.service.UserErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(IdentityVerificationController.class)
@Import(GlobalExceptionHandler.class)
@DisplayName("API-USR-16 공용 포트원 본인인증 컨트롤러 검증 테스트")
class IdentityVerificationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private IdentityVerificationTokenService identityVerificationTokenService;

    @Test
    @DisplayName("본인인증 확인 토큰 발급 성공 시 200과 마스킹 정보를 반환한다")
    void 본인인증_확인_토큰_발급_성공_응답을_반환한다() throws Exception {
        when(identityVerificationTokenService.issueVerificationToken(isNull(), any()))
            .thenReturn(new IdentityVerificationTokenResponse(
                "vt_test_token",
                "홍길동",
                "1997.05.**",
                "010-****-5678"
            ));

        mockMvc.perform(post("/api/v1/auth/identity-verifications")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "identityVerificationId": "iv_test001",
                      "purpose": "FIND_LOGIN_ID"
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.verificationToken").value("vt_test_token"))
            .andExpect(jsonPath("$.name").value("홍길동"))
            .andExpect(jsonPath("$.birthDateMasked").value("1997.05.**"))
            .andExpect(jsonPath("$.phoneMasked").value("010-****-5678"));
    }

    @Test
    @DisplayName("RESET_PIN 요청 시 X-User-Id 헤더를 서비스로 전달한다")
    void PIN_재설정_요청은_X_User_Id_헤더를_전달한다() throws Exception {
        when(identityVerificationTokenService.issueVerificationToken(eq("42"), any()))
            .thenReturn(new IdentityVerificationTokenResponse(
                "vt_pin_token",
                "홍길동",
                "1997.05.**",
                "010-****-5678"
            ));

        mockMvc.perform(post("/api/v1/auth/identity-verifications")
                .header("X-User-Id", "42")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "identityVerificationId": "iv_pin001",
                      "purpose": "RESET_PIN"
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.verificationToken").value("vt_pin_token"));
    }

    @Test
    @DisplayName("필수 필드 누락 시 400 VALIDATION_FAILED를 반환한다")
    void 본인인증_요청_필수값_누락_시_400을_반환한다() throws Exception {
        mockMvc.perform(post("/api/v1/auth/identity-verifications")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "identityVerificationId": ""
                    }
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("identityVerificationId가 DB 컬럼 길이(64자)를 초과하면 400 VALIDATION_FAILED를 반환한다")
    void 본인인증_ID가_64자를_초과하면_400을_반환한다() throws Exception {
        String tooLongId = "a".repeat(65);
        mockMvc.perform(post("/api/v1/auth/identity-verifications")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "identityVerificationId": "%s",
                      "purpose": "FIND_LOGIN_ID"
                    }
                    """.formatted(tooLongId)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("본인 불일치 시 403 IDENTITY_MISMATCH를 반환한다")
    void 본인_불일치_시_403을_반환한다() throws Exception {
        when(identityVerificationTokenService.issueVerificationToken(isNull(), any()))
            .thenThrow(new BusinessException(UserErrorCode.IDENTITY_MISMATCH));

        mockMvc.perform(post("/api/v1/auth/identity-verifications")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "identityVerificationId": "iv_other",
                      "purpose": "RESET_PASSWORD",
                      "loginId": "baro2026"
                    }
                    """))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("IDENTITY_MISMATCH"));
    }

    @Test
    @DisplayName("포트원 503 장애 시 503 UPSTREAM_UNAVAILABLE을 반환한다")
    void 포트원_503_장애_시_503을_반환한다() throws Exception {
        when(identityVerificationTokenService.issueVerificationToken(isNull(), any()))
            .thenThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        mockMvc.perform(post("/api/v1/auth/identity-verifications")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "identityVerificationId": "iv_timeout",
                      "purpose": "FIND_LOGIN_ID"
                    }
                    """))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
    }
}
