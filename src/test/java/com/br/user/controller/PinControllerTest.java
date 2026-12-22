package com.br.user.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.GlobalExceptionHandler;
import com.br.user.dto.CompleteSignupResponse;
import com.br.user.dto.TokenPair;
import com.br.user.service.SignupCompleteService;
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

@WebMvcTest(PinController.class)
@Import(GlobalExceptionHandler.class)
@DisplayName("API-USR-08 가입 완료(PIN·주계좌) 컨트롤러 검증 테스트")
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
}
