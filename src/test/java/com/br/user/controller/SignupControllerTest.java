package com.br.user.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.error.BusinessException;
import com.br.common.error.GlobalExceptionHandler;
import com.br.user.dto.LoginIdAvailabilityResponse;
import com.br.user.dto.SignupIdentityResponse;
import com.br.user.dto.SignupStartResponse;
import com.br.user.dto.TermsAgreementResponse;
import com.br.user.dto.TermsItemResponse;
import com.br.user.dto.TermsListResponse;
import com.br.user.dto.TokenPair;
import com.br.user.entity.TermsCode;
import com.br.user.service.SignupService;
import com.br.user.service.UserErrorCode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(SignupController.class)
@Import(GlobalExceptionHandler.class)
@DisplayName("API-USR-01·02 회원가입 컨트롤러 검증 테스트")
class SignupControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private SignupService signupService;

    @Test
    void 유효한_아이디_형식이면_200과_available_필드를_반환한다() throws Exception {
        when(signupService.checkLoginIdAvailability("baro2026"))
            .thenReturn(new LoginIdAvailabilityResponse(true));

        mockMvc.perform(get("/api/v1/auth/login-ids/baro2026/availability"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.available").value(true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "Baro01", "user_01", "abcdefghijklmnopqrstu"})
    void 아이디_규칙을_위반하면_400_VALIDATION_FAILED를_반환한다(String invalidLoginId) throws Exception {
        mockMvc.perform(get("/api/v1/auth/login-ids/{loginId}/availability", invalidLoginId))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
            .andExpect(jsonPath("$.fieldErrors[0].field").value("loginId"));
    }

    @Test
    void 회원가입_시작이_성공하면_201과_TERMS_토큰을_반환한다() throws Exception {
        Instant expiresAt = Instant.parse("2026-12-18T06:30:00Z");
        SignupStartResponse response = new SignupStartResponse(
            "TERMS",
            new TokenPair("access.jwt", expiresAt, "refresh.token", expiresAt)
        );
        when(signupService.startSignup(any())).thenReturn(response);

        mockMvc.perform(post("/api/v1/auth/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "loginId": "baro2026",
                      "password": "pass1234!",
                      "passwordConfirm": "pass1234!"
                    }
                    """))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.nextStep").value("TERMS"))
            .andExpect(jsonPath("$.tokens.accessToken").value("access.jwt"))
            .andExpect(jsonPath("$.tokens.accessTokenExpiresAt").value("2026-12-18T06:30:00Z"))
            .andExpect(jsonPath("$.tokens.refreshToken").value("refresh.token"))
            .andExpect(jsonPath("$.tokens.refreshTokenExpiresAt").value("2026-12-18T06:30:00Z"))
            .andExpect(jsonPath("$.tokens.expiresIn").doesNotExist());
    }

    @Test
    void 회원가입_시작_시_비밀번호_정책을_위반하면_422_PASSWORD_POLICY를_반환한다() throws Exception {
        when(signupService.startSignup(any()))
            .thenThrow(new BusinessException(UserErrorCode.PASSWORD_POLICY));

        mockMvc.perform(post("/api/v1/auth/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "loginId": "baro2026",
                      "password": "weak",
                      "passwordConfirm": "weak"
                    }
                    """))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("PASSWORD_POLICY"));
    }

    @Test
    void 회원가입_시작_시_비밀번호_확인이_다르면_422_PASSWORD_CONFIRM_MISMATCH를_반환한다() throws Exception {
        when(signupService.startSignup(any()))
            .thenThrow(new BusinessException(UserErrorCode.PASSWORD_CONFIRM_MISMATCH));

        mockMvc.perform(post("/api/v1/auth/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "loginId": "baro2026",
                      "password": "pass1234!",
                      "passwordConfirm": "pass1234?"
                    }
                    """))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("PASSWORD_CONFIRM_MISMATCH"));
    }

    @Test
    void 회원가입_시작_시_이미_점유된_아이디면_409_LOGIN_ID_TAKEN을_반환한다() throws Exception {
        when(signupService.startSignup(any()))
            .thenThrow(new BusinessException(UserErrorCode.LOGIN_ID_TAKEN));

        mockMvc.perform(post("/api/v1/auth/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "loginId": "active01",
                      "password": "pass1234!",
                      "passwordConfirm": "pass1234!"
                    }
                    """))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("LOGIN_ID_TAKEN"));
    }

    @Test
    void 약관_목록_조회_시_200과_items_배열을_반환한다() throws Exception {
        when(signupService.getTerms("SIGNUP")).thenReturn(new TermsListResponse(List.of(
            new TermsItemResponse("terms-service", TermsCode.SERVICE, "서비스 이용약관", "2026-12-01", true, "/terms/service")
        )));

        mockMvc.perform(get("/api/v1/terms").param("scope", "SIGNUP"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].code").value("SERVICE"))
            .andExpect(jsonPath("$.items[0].version").value("2026-12-01"))
            .andExpect(jsonPath("$.items[0].required").value(true));
    }

    @Test
    void 약관_동의가_성공하면_200과_IDENTITY_단계_및_본인인증_ID를_반환한다() throws Exception {
        String signupId = "11111111-2222-3333-4444-555555555555";
        when(signupService.agreeTerms(eq(signupId), any())).thenReturn(new TermsAgreementResponse(
            Instant.parse("2026-12-19T05:00:00Z"),
            "IDENTITY",
            "iv_11112222333344445555666677778888"
        ));

        mockMvc.perform(put("/api/v1/me/terms-agreements")
                .header("X-Signup-Id", signupId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "agreements": [
                        { "termsId": "terms-service", "version": "2026-12-01", "agreed": true },
                        { "termsId": "terms-privacy", "version": "2026-12-01", "agreed": true },
                        { "termsId": "terms-esign", "version": "2026-12-01", "agreed": true }
                      ]
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.agreedAt").value("2026-12-19T05:00:00Z"))
            .andExpect(jsonPath("$.nextStep").value("IDENTITY"))
            .andExpect(jsonPath("$.identityVerificationId").value("iv_11112222333344445555666677778888"));
    }

    @Test
    void 약관_동의_요청에_agreed가_누락되면_400_VALIDATION_FAILED를_반환한다() throws Exception {
        mockMvc.perform(put("/api/v1/me/terms-agreements")
                .header("X-Signup-Id", "11111111-2222-3333-4444-555555555555")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "agreements": [
                        { "termsId": "terms-service", "version": "2026-12-01" }
                      ]
                    }
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void 약관_동의_목록이_비어_있으면_서비스_검증을_거쳐_422_TERMS_REQUIRED를_반환한다() throws Exception {
        when(signupService.agreeTerms(any(), any()))
            .thenThrow(new BusinessException(UserErrorCode.TERMS_REQUIRED));

        mockMvc.perform(put("/api/v1/me/terms-agreements")
                .header("X-Signup-Id", "11111111-2222-3333-4444-555555555555")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "agreements": []
                    }
                    """))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("TERMS_REQUIRED"));
    }

    @Test
    void 필수_약관_미동의_시_422_TERMS_REQUIRED를_반환한다() throws Exception {
        when(signupService.agreeTerms(any(), any()))
            .thenThrow(new BusinessException(UserErrorCode.TERMS_REQUIRED));

        mockMvc.perform(put("/api/v1/me/terms-agreements")
                .header("X-Signup-Id", "11111111-2222-3333-4444-555555555555")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "agreements": [
                        { "termsId": "terms-service", "version": "2026-12-01", "agreed": false }
                      ]
                    }
                    """))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("TERMS_REQUIRED"));
    }

    @Test
    void 약관_버전_불일치_시_422_TERMS_VERSION_MISMATCH를_반환한다() throws Exception {
        when(signupService.agreeTerms(any(), any()))
            .thenThrow(new BusinessException(UserErrorCode.TERMS_VERSION_MISMATCH));

        mockMvc.perform(put("/api/v1/me/terms-agreements")
                .header("X-Signup-Id", "11111111-2222-3333-4444-555555555555")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "agreements": [
                        { "termsId": "terms-service", "version": "2025-01-01", "agreed": true }
                      ]
                    }
                    """))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("TERMS_VERSION_MISMATCH"));
    }

    @Test
    void 가입_예약이_만료되면_410_SIGNUP_EXPIRED를_반환한다() throws Exception {
        when(signupService.agreeTerms(any(), any()))
            .thenThrow(new BusinessException(UserErrorCode.SIGNUP_EXPIRED));

        mockMvc.perform(put("/api/v1/me/terms-agreements")
                .header("X-Signup-Id", "11111111-2222-3333-4444-555555555555")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "agreements": [
                        { "termsId": "terms-service", "version": "2026-12-01", "agreed": true },
                        { "termsId": "terms-privacy", "version": "2026-12-01", "agreed": true },
                        { "termsId": "terms-esign", "version": "2026-12-01", "agreed": true }
                      ]
                    }
                    """))
            .andExpect(status().isGone())
            .andExpect(jsonPath("$.code").value("SIGNUP_EXPIRED"));
    }

    @Test
    void 가입_본인인증이_성공하면_200과_PENDING_마스킹_정보_및_ONBOARDING_토큰을_반환한다() throws Exception {
        String signupId = "11111111-2222-3333-4444-555555555555";
        Instant atExp = Instant.parse("2026-12-19T05:15:00Z");
        Instant rtExp = Instant.parse("2026-12-26T05:00:00Z");
        when(signupService.completeIdentityVerification(eq(signupId), any())).thenReturn(
            new SignupIdentityResponse(
                "PENDING",
                "ACCOUNT",
                "홍길동",
                "1997.05.**",
                "010-****-5678",
                new TokenPair("onboarding.jwt", atExp, "onboarding.rt", rtExp),
                null
            )
        );

        mockMvc.perform(post("/api/v1/me/identity")
                .header("X-Signup-Id", signupId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "identityVerificationId": "iv_11112222333344445555666677778888"
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PENDING"))
            .andExpect(jsonPath("$.nextStep").value("ACCOUNT"))
            .andExpect(jsonPath("$.name").value("홍길동"))
            .andExpect(jsonPath("$.birthDateMasked").value("1997.05.**"))
            .andExpect(jsonPath("$.phoneMasked").value("010-****-5678"))
            .andExpect(jsonPath("$.tokens.accessToken").value("onboarding.jwt"))
            .andExpect(jsonPath("$.resumeLoginId").doesNotExist());
    }

    @Test
    void 동일_CI의_ACTIVE_회원이_있으면_409_DUPLICATE_IDENTITY와_details_maskedLoginId를_반환한다() throws Exception {
        when(signupService.completeIdentityVerification(any(), any()))
            .thenThrow(new BusinessException(UserErrorCode.DUPLICATE_IDENTITY, Map.of("maskedLoginId", "ba******")));

        mockMvc.perform(post("/api/v1/me/identity")
                .header("X-Signup-Id", "11111111-2222-3333-4444-555555555555")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "identityVerificationId": "iv_11112222333344445555666677778888"
                    }
                    """))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("DUPLICATE_IDENTITY"))
            .andExpect(jsonPath("$.details.maskedLoginId").value("ba******"));
    }

    @Test
    void 만_19세_미만이면_422_UNDERAGE를_반환한다() throws Exception {
        when(signupService.completeIdentityVerification(any(), any()))
            .thenThrow(new BusinessException(UserErrorCode.UNDERAGE));

        mockMvc.perform(post("/api/v1/me/identity")
                .header("X-Signup-Id", "11111111-2222-3333-4444-555555555555")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "identityVerificationId": "iv_11112222333344445555666677778888"
                    }
                    """))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("UNDERAGE"));
    }
}
