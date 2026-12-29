package com.br.user.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.GlobalExceptionHandler;
import com.br.common.web.CommonWebConfig;
import com.br.user.dto.AccountView;
import com.br.user.dto.KakaoLinkRequest;
import com.br.user.dto.KakaoLinkResponse;
import com.br.user.dto.MeResponse;
import com.br.user.dto.OpenContractItem;
import com.br.user.dto.PasswordVerificationResponse;
import com.br.user.service.KakaoLinkService;
import com.br.user.service.MeQueryService;
import com.br.user.service.MemberWithdrawalService;
import com.br.user.service.PasswordChangeService;
import com.br.user.service.PasswordVerificationService;
import com.br.user.service.UserErrorCode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(MeController.class)
@Import({GlobalExceptionHandler.class, CommonWebConfig.class})
@DisplayName("API-USR-19·21·22·24 내 정보·비밀번호·탈퇴 컨트롤러 검증 테스트")
class MeControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private KakaoLinkService kakaoLinkService;

    @MockitoBean
    private MeQueryService meQueryService;

    @MockitoBean
    private PasswordVerificationService passwordVerificationService;

    @MockitoBean
    private PasswordChangeService passwordChangeService;

    @MockitoBean
    private MemberWithdrawalService memberWithdrawalService;

    @Test
    void 카카오_연동은_인증된_회원으로_처리하고_연동_결과를_반환한다() throws Exception {
        when(kakaoLinkService.link(
            org.mockito.ArgumentMatchers.argThat(user -> user.userId() == 10L),
            eq("sid-kakao-1"),
            eq(new KakaoLinkRequest("test-code", "app://callback"))
        )).thenReturn(new KakaoLinkResponse(true));
        mockMvc.perform(post("/api/v1/me/social/kakao")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-kakao-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"authorizationCode":"test-code","redirectUri":"app://callback"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.kakaoLinked").value(true));
    }

    @Test
    void 인증_헤더가_없으면_카카오_연동을_거절한다() throws Exception {
        mockMvc.perform(post("/api/v1/me/social/kakao")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"authorizationCode":"test-code","redirectUri":"app://callback"}
                    """))
            .andExpect(status().isUnauthorized());
        verifyNoInteractions(kakaoLinkService);
    }

    @Test
    void 카카오_인가_코드를_입력하지_않으면_400을_반환한다() throws Exception {
        mockMvc.perform(post("/api/v1/me/social/kakao")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"authorizationCode":" ","redirectUri":"app://callback"}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verifyNoInteractions(kakaoLinkService);
    }

    @Test
    void API_USR_19_내_정보_조회_성공시_200_OK와_no_store_헤더를_반환한다() throws Exception {
        MeResponse response = new MeResponse(
            10L,
            "baro2026",
            "ACTIVE",
            "NONE",
            "홍길동",
            "010-****-5678",
            LocalDate.of(1999, 4, 15),
            new AccountView("acct_1", "901", "모의은행 A", null, "901-***-***123"),
            true,
            false,
            0,
            false
        );
        when(meQueryService.getMe(10L)).thenReturn(response);

        mockMvc.perform(get("/api/v1/me")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.userId").value(10))
            .andExpect(jsonPath("$.loginId").value("baro2026"))
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.nextStep").value("NONE"))
            .andExpect(jsonPath("$.name").value("홍길동"))
            .andExpect(jsonPath("$.phoneMasked").value("010-****-5678"))
            .andExpect(jsonPath("$.birthDate").value("1999-04-15"))
            .andExpect(jsonPath("$.primaryAccount.bankCode").value("901"))
            .andExpect(jsonPath("$.primaryAccount.maskedNumber").value("901-***-***123"))
            .andExpect(jsonPath("$.pinSet").value(true))
            .andExpect(jsonPath("$.pinLocked").value(false))
            .andExpect(jsonPath("$.pinFailedCount").value(0))
            .andExpect(jsonPath("$.kakaoLinked").value(false));
    }

    @Test
    void API_USR_24_비밀번호_확인_성공시_200_OK와_확인_토큰을_반환한다() throws Exception {
        when(passwordVerificationService.verifyCurrentPassword(eq(10L), any()))
            .thenReturn(new PasswordVerificationResponse("pvt_token_123"));

        mockMvc.perform(post("/api/v1/me/password/verifications")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"password": "OldPassword1!", "purpose": "CHANGE_PASSWORD"}
                    """))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.verificationToken").value("pvt_token_123"));
    }

    @Test
    void API_USR_24_비밀번호_불일치시_422_CURRENT_PASSWORD_MISMATCH를_반환한다() throws Exception {
        when(passwordVerificationService.verifyCurrentPassword(eq(10L), any()))
            .thenThrow(new BusinessException(UserErrorCode.CURRENT_PASSWORD_MISMATCH));

        mockMvc.perform(post("/api/v1/me/password/verifications")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"password": "Wrong1!", "purpose": "WITHDRAW"}
                    """))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("CURRENT_PASSWORD_MISMATCH"));
    }

    @Test
    void API_USR_24_시도_초과시_429_RATE_LIMITED를_반환한다() throws Exception {
        when(passwordVerificationService.verifyCurrentPassword(eq(10L), any()))
            .thenThrow(new BusinessException(CommonErrorCode.RATE_LIMITED));

        mockMvc.perform(post("/api/v1/me/password/verifications")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"password": "Wrong1!", "purpose": "CHANGE_PASSWORD"}
                    """))
            .andExpect(status().isTooManyRequests())
            .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    @Test
    void API_USR_21_비밀번호_변경_성공시_204_NO_CONTENT를_반환한다() throws Exception {
        doNothing().when(passwordChangeService).changePassword(eq(10L), eq("sid-1"), any());

        mockMvc.perform(put("/api/v1/me/password")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "verificationToken": "pvt_token_123",
                      "newPassword": "newpassword1!",
                      "newPasswordConfirm": "newpassword1!"
                    }
                    """))
            .andExpect(status().isNoContent());
    }

    @Test
    void API_USR_22_진행중_계약이_있으면_409_WITHDRAWAL_BLOCKED와_openContracts를_반환한다() throws Exception {
        List<OpenContractItem> openContracts = List.of(
            new OpenContractItem(101L, "BR-2026-0001", "REPAYING"),
            new OpenContractItem(102L, null, "NEGOTIATING")
        );
        doThrow(new BusinessException(UserErrorCode.WITHDRAWAL_BLOCKED, Map.of("openContracts", openContracts)))
            .when(memberWithdrawalService).withdraw(eq(10L), eq("sid-1"), any());

        mockMvc.perform(post("/api/v1/me/withdrawal")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"verificationToken": "pvt_withdraw", "retentionConsent": true}
                    """))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("WITHDRAWAL_BLOCKED"))
            .andExpect(jsonPath("$.details.openContracts.length()").value(2))
            .andExpect(jsonPath("$.details.openContracts[0].contractId").value(101))
            .andExpect(jsonPath("$.details.openContracts[0].contractNo").value("BR-2026-0001"))
            .andExpect(jsonPath("$.details.openContracts[1].contractNo").doesNotExist());
    }

    @Test
    void API_USR_22_회원_탈퇴_성공시_204_NO_CONTENT를_반환한다() throws Exception {
        doNothing().when(memberWithdrawalService).withdraw(eq(10L), eq("sid-1"), any());

        mockMvc.perform(post("/api/v1/me/withdrawal")
                .header("X-User-Id", "10")
                .header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"verificationToken": "pvt_withdraw", "retentionConsent": true}
                    """))
            .andExpect(status().isNoContent());
    }
}
