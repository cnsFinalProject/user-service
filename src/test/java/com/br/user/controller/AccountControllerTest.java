package com.br.user.controller;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.GlobalExceptionHandler;
import com.br.user.dto.AccountCandidatesResponse;
import com.br.user.dto.AccountView;
import com.br.user.service.AccountCandidateService;
import com.br.user.service.UserErrorCode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(AccountController.class)
@Import(GlobalExceptionHandler.class)
@DisplayName("API-USR-06 주계좌 후보 조회 컨트롤러 검증 테스트")
class AccountControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AccountCandidateService accountCandidateService;

    @Test
    void 주계좌_후보_조회_성공시_200_OK와_items를_반환한다() throws Exception {
        when(accountCandidateService.listCandidates("10", "SIGNUP")).thenReturn(
            new AccountCandidatesResponse(List.of(
                new AccountView("acct_ref_mock_901_001", "901", "모의은행 A", "모의은행 A 입출금", "901-***-***123")
            ))
        );

        mockMvc.perform(get("/api/v1/me/accounts/candidates")
                .header("X-User-Id", "10")
                .param("purpose", "SIGNUP"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].accountRef").value("acct_ref_mock_901_001"))
            .andExpect(jsonPath("$.items[0].bankCode").value("901"))
            .andExpect(jsonPath("$.items[0].bankName").value("모의은행 A"))
            .andExpect(jsonPath("$.items[0].productName").value("모의은행 A 입출금"))
            .andExpect(jsonPath("$.items[0].maskedNumber").value("901-***-***123"));
    }

    @Test
    void X_User_Id_헤더가_누락되면_401_UNAUTHENTICATED를_반환한다() throws Exception {
        when(accountCandidateService.listCandidates(null, "SIGNUP"))
            .thenThrow(new BusinessException(CommonErrorCode.UNAUTHENTICATED));

        mockMvc.perform(get("/api/v1/me/accounts/candidates")
                .param("purpose", "SIGNUP"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void purpose_파라미터가_누락되면_400_VALIDATION_FAILED를_반환한다() throws Exception {
        when(accountCandidateService.listCandidates("10", null))
            .thenThrow(new BusinessException(CommonErrorCode.VALIDATION_FAILED));

        mockMvc.perform(get("/api/v1/me/accounts/candidates")
                .header("X-User-Id", "10"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void 만료된_가입_대기_회원이면_410_SIGNUP_EXPIRED를_반환한다() throws Exception {
        when(accountCandidateService.listCandidates("11", "SIGNUP"))
            .thenThrow(new BusinessException(UserErrorCode.SIGNUP_EXPIRED));

        mockMvc.perform(get("/api/v1/me/accounts/candidates")
                .header("X-User-Id", "11")
                .param("purpose", "SIGNUP"))
            .andExpect(status().isGone())
            .andExpect(jsonPath("$.code").value("SIGNUP_EXPIRED"));
    }

    @Test
    void PENDING_회원이_CHANGE를_요청하면_403_ONBOARDING_INCOMPLETE와_nextStep을_반환한다() throws Exception {
        when(accountCandidateService.listCandidates("13", "CHANGE"))
            .thenThrow(new BusinessException(CommonErrorCode.ONBOARDING_INCOMPLETE, Map.of("nextStep", "ACCOUNT")));

        mockMvc.perform(get("/api/v1/me/accounts/candidates")
                .header("X-User-Id", "13")
                .param("purpose", "CHANGE"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ONBOARDING_INCOMPLETE"))
            .andExpect(jsonPath("$.details.nextStep").value("ACCOUNT"));
    }
}
