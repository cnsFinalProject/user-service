package com.br.user.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.GlobalExceptionHandler;
import com.br.common.web.CommonWebConfig;
import com.br.user.dto.CompleteSignupResponse;
import com.br.user.dto.PinApprovalResponse;
import com.br.user.dto.TokenPair;
import com.br.user.service.PinApprovalService;
import com.br.user.service.PinChangeService;
import com.br.user.service.SignupCompleteService;
import com.br.user.service.UserErrorCode;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(PinController.class)
@Import({GlobalExceptionHandler.class, CommonWebConfig.class})
@DisplayName("API-USR-08·09 PIN 설정 및 승인 토큰 발급 컨트롤러 검증 테스트")
class PinControllerTest {

    private static final String VALID_BODY = """
        {
          "pin": "258147",
          "pinConfirm": "258147",
          "candidateId": "acct_ref_mock_901_001",
          "consents": [
            {"termsId": "terms-ob-inquiry", "version": "2026-12-01", "agreed": true},
            {"termsId": "terms-ob-withdraw", "version": "2026-12-01", "agreed": true}
          ]
        }
        """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private SignupCompleteService signupCompleteService;

    @MockitoBean
    private PinApprovalService pinApprovalService;

    @MockitoBean
    private PinChangeService pinChangeService;

    @Test
    void 가입_완료_성공시_200_OK와_ACTIVE_상태_및_USER_토큰을_반환한다() throws Exception {
        TokenPair pair = new TokenPair(
            "user.jwt",
            Instant.parse("2026-12-22T08:15:00Z"),
            "user.rt",
            Instant.parse("2027-01-05T08:00:00Z")
        );
        when(signupCompleteService.completeSignup(eq("10"), eq("sid-onb"), any()))
            .thenReturn(new CompleteSignupResponse("ACTIVE", pair));

        mockMvc.perform(put("/api/v1/me/pin")
                .header("X-User-Id", "10")
                .header("X-Session-Id", "sid-onb")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.tokens.accessToken").value("user.jwt"))
            .andExpect(jsonPath("$.tokens.refreshToken").value("user.rt"));
    }

    @Test
    void PIN_정책_위반시_422_PIN_POLICY를_반환한다() throws Exception {
        when(signupCompleteService.completeSignup(eq("10"), eq("sid-onb"), any()))
            .thenThrow(new BusinessException(UserErrorCode.PIN_POLICY));

        mockMvc.perform(put("/api/v1/me/pin")
                .header("X-User-Id", "10")
                .header("X-Session-Id", "sid-onb")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("PIN_POLICY"));
    }

    @Test
    void 세션_헤더_누락시_401_UNAUTHENTICATED를_반환한다() throws Exception {
        when(signupCompleteService.completeSignup(eq("10"), eq(null), any()))
            .thenThrow(new BusinessException(CommonErrorCode.UNAUTHENTICATED));

        mockMvc.perform(put("/api/v1/me/pin")
                .header("X-User-Id", "10")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void consents가_누락되어도_400이_아닌_서비스_422_CONSENT_REQUIRED에_도달한다() throws Exception {
        String bodyWithoutConsents = """
            {
              "pin": "258147",
              "pinConfirm": "258147",
              "candidateId": "acct_ref_mock_901_001"
            }
            """;
        when(signupCompleteService.completeSignup(eq("10"), eq("sid-onb"), any()))
            .thenThrow(new BusinessException(UserErrorCode.CONSENT_REQUIRED));

        mockMvc.perform(put("/api/v1/me/pin")
                .header("X-User-Id", "10")
                .header("X-Session-Id", "sid-onb")
                .contentType(MediaType.APPLICATION_JSON)
                .content(bodyWithoutConsents))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("CONSENT_REQUIRED"));
    }

    @Test
    void Valkey_승격_장애시_503_UPSTREAM_UNAVAILABLE을_반환한다() throws Exception {
        when(signupCompleteService.completeSignup(eq("10"), eq("sid-onb"), any()))
            .thenThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE));

        mockMvc.perform(put("/api/v1/me/pin")
                .header("X-User-Id", "10")
                .header("X-Session-Id", "sid-onb")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
    }

    @Test
    void PIN_인증_성공시_200_OK와_1회용_승인_토큰을_반환한다() throws Exception {
        Instant expiresAt = Instant.parse("2026-12-25T02:03:00Z");
        when(pinApprovalService.issueApprovalToken(eq(10L), any()))
            .thenReturn(new PinApprovalResponse("pat_token_value", expiresAt));

        mockMvc.perform(post("/api/v1/me/pin/approvals")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"pin": "258147", "purpose": "DISBURSE", "targetId": 55}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.approvalToken").value("pat_token_value"))
            .andExpect(jsonPath("$.expiresAt").value("2026-12-25T02:03:00Z"));
    }

    @Test
    void PIN_불일치시_422_PIN_MISMATCH와_remainingAttempts를_반환한다() throws Exception {
        when(pinApprovalService.issueApprovalToken(eq(10L), any()))
            .thenThrow(new BusinessException(UserErrorCode.PIN_MISMATCH, Map.of("remainingAttempts", 3)));

        mockMvc.perform(post("/api/v1/me/pin/approvals")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"pin": "111222", "purpose": "REPAY", "targetId": 77}
                    """))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("PIN_MISMATCH"))
            .andExpect(jsonPath("$.details.remainingAttempts").value(3));
    }

    @Test
    void PIN_잠금시_423_PIN_LOCKED를_반환한다() throws Exception {
        when(pinApprovalService.issueApprovalToken(eq(10L), any()))
            .thenThrow(new BusinessException(UserErrorCode.PIN_LOCKED));

        mockMvc.perform(post("/api/v1/me/pin/approvals")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"pin": "258147", "purpose": "CHANGE_PIN"}
                    """))
            .andExpect(status().isLocked())
            .andExpect(jsonPath("$.code").value("PIN_LOCKED"));
    }

    @Test
    void PIN이_6자리_숫자가_아니면_400_VALIDATION_FAILED를_반환한다() throws Exception {
        mockMvc.perform(post("/api/v1/me/pin/approvals")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"pin": "12ab", "purpose": "CHANGE_PIN"}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void API_USR_23_PIN_변경_성공시_204_NO_CONTENT를_반환한다() throws Exception {
        doNothing().when(pinChangeService).changePin(eq(10L), any());

        mockMvc.perform(patch("/api/v1/me/pin")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"approvalToken": "pat_change_pin", "pin": "369258", "pinConfirm": "369258"}
                    """))
            .andExpect(status().isNoContent());
    }

    @Test
    void API_USR_23_동일_PIN이면_422_PIN_SAME_AS_BEFORE를_반환한다() throws Exception {
        doThrow(new BusinessException(UserErrorCode.PIN_SAME_AS_BEFORE))
            .when(pinChangeService).changePin(eq(10L), any());

        mockMvc.perform(patch("/api/v1/me/pin")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"approvalToken": "pat_change_pin", "pin": "258147", "pinConfirm": "258147"}
                    """))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("PIN_SAME_AS_BEFORE"));
    }

    @Test
    void API_USR_23_승인_토큰이_유효하지_않으면_403_PIN_APPROVAL_INVALID를_반환한다() throws Exception {
        doThrow(new BusinessException(UserErrorCode.PIN_APPROVAL_INVALID))
            .when(pinChangeService).changePin(eq(10L), any());

        mockMvc.perform(patch("/api/v1/me/pin")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"approvalToken": "pat_invalid", "pin": "369258", "pinConfirm": "369258"}
                    """))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("PIN_APPROVAL_INVALID"));
    }
}
