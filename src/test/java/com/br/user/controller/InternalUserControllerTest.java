package com.br.user.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.error.GlobalExceptionHandler;
import com.br.common.web.ServiceTokenInterceptor;
import com.br.user.dto.InternalTransferAccountResponse;
import com.br.user.dto.InternalUserLookupResponse;
import com.br.user.dto.InternalUserPhoneResponse;
import com.br.user.dto.InternalUserSummaryResponse;
import com.br.user.entity.MemberStatus;
import com.br.user.service.InternalUserQueryService;
import com.br.user.service.UserErrorCode;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@DisplayName("내부 회원 조회 컨트롤러 및 서비스 토큰 검증")
class InternalUserControllerTest {

    private static final String TOKEN = "test-service-token";

    private final InternalUserQueryService service = mock(InternalUserQueryService.class);
    private final MockMvc mockMvc = MockMvcBuilders
        .standaloneSetup(new InternalUserController(service))
        .addMappedInterceptors(new String[] {"/internal/**"}, new ServiceTokenInterceptor(TOKEN))
        .setControllerAdvice(new GlobalExceptionHandler())
        .build();

    @Test
    void 정상_서비스_토큰으로_INT_USR_01_조회시_명세_필드_그대로_반환한다() throws Exception {
        when(service.getUserSummary(7L)).thenReturn(new InternalUserSummaryResponse(
            "홍길동",
            LocalDate.of(1995, 5, 10),
            "010-****-5678",
            "baro2026",
            MemberStatus.ACTIVE,
            true,
            true
        ));

        mockMvc.perform(get("/internal/users/{userId}/summary", 7L)
                .header(ServiceTokenInterceptor.HEADER, TOKEN))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.name").value("홍길동"))
            .andExpect(jsonPath("$.birthDate").value("1995-05-10"))
            .andExpect(jsonPath("$.phoneMasked").value("010-****-5678"))
            .andExpect(jsonPath("$.loginId").value("baro2026"))
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.primaryAccountSet").value(true))
            .andExpect(jsonPath("$.pinSet").value(true));
    }

    @Test
    void 정상_서비스_토큰으로_INT_USR_02_조회시_명세_필드_그대로_반환한다() throws Exception {
        when(service.findUserByLoginId("baro2026")).thenReturn(new InternalUserLookupResponse(
            7L,
            "홍*동",
            "5678",
            MemberStatus.ACTIVE
        ));

        mockMvc.perform(get("/internal/users/by-login-id/{loginId}", "baro2026")
                .header(ServiceTokenInterceptor.HEADER, TOKEN))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.userId").value(7))
            .andExpect(jsonPath("$.nameMasked").value("홍*동"))
            .andExpect(jsonPath("$.phoneLast4").value("5678"))
            .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void 서비스_토큰이_없거나_사용자_헤더만_보내면_401로_거절하고_서비스를_호출하지_않는다() throws Exception {
        mockMvc.perform(get("/internal/users/{userId}/summary", 7L)
                .header("X-User-Id", "7")
                .header("X-User-Role", "USER"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "wrong-token"})
    void 서비스_토큰이_비어있거나_틀리면_401로_거절하고_서비스를_호출하지_않는다(String invalidToken) throws Exception {
        mockMvc.perform(get("/internal/users/by-login-id/{loginId}", "baro2026")
                .header(ServiceTokenInterceptor.HEADER, invalidToken))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        verifyNoInteractions(service);
    }

    @Test
    void 미존재_회원_조회시_404_NOT_FOUND를_반환한다() throws Exception {
        when(service.getUserSummary(999L)).thenThrow(new BusinessException(CommonErrorCode.NOT_FOUND));

        mockMvc.perform(get("/internal/users/{userId}/summary", 999L)
                .header(ServiceTokenInterceptor.HEADER, TOKEN))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void userId가_숫자가_아니면_400_VALIDATION_FAILED를_반환한다() throws Exception {
        mockMvc.perform(get("/internal/users/{userId}/summary", "not-a-number")
                .header(ServiceTokenInterceptor.HEADER, TOKEN))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        verifyNoInteractions(service);
    }

    @Test
    void 정상_서비스_토큰으로_INT_USR_05_조회시_no_store_헤더와_계좌정보를_반환한다() throws Exception {
        when(service.getTransferAccount(7L)).thenReturn(new InternalTransferAccountResponse(
            "123456789012345678901234",
            "088",
            "홍길동"
        ));

        mockMvc.perform(get("/internal/users/{userId}/transfer-account", 7L)
                .header(ServiceTokenInterceptor.HEADER, TOKEN))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.fintechUseNum").value("123456789012345678901234"))
            .andExpect(jsonPath("$.bankCode").value("088"))
            .andExpect(jsonPath("$.holderName").value("홍길동"));
    }

    @Test
    void INT_USR_05_서비스_토큰_누락시_401로_차단한다() throws Exception {
        mockMvc.perform(get("/internal/users/{userId}/transfer-account", 7L))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        verifyNoInteractions(service);
    }

    @Test
    void 휴대폰_조회는_정상_토큰이면_번호와_캐시_금지_헤더를_반환한다() throws Exception {
        when(service.getUserPhone(7L)).thenReturn(new InternalUserPhoneResponse("01012345678"));

        mockMvc.perform(get("/internal/users/{userId}/phone", 7L)
                .header(ServiceTokenInterceptor.HEADER, TOKEN))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.phone").value("01012345678"));
    }

    @Test
    void 휴대폰_조회는_토큰이_없으면_401로_차단한다() throws Exception {
        mockMvc.perform(get("/internal/users/7/phone"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        verifyNoInteractions(service);
    }

    @Test
    void 휴대폰_조회는_토큰이_틀리면_401로_차단한다() throws Exception {
        mockMvc.perform(get("/internal/users/7/phone")
                .header(ServiceTokenInterceptor.HEADER, "wrong-token"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        verifyNoInteractions(service);
    }

    @Test
    void 휴대폰_조회_대상이_없으면_404_MEMBER_NOT_FOUND를_반환한다() throws Exception {
        when(service.getUserPhone(7L)).thenThrow(new BusinessException(UserErrorCode.MEMBER_NOT_FOUND));

        mockMvc.perform(get("/internal/users/7/phone")
                .header(ServiceTokenInterceptor.HEADER, TOKEN))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
    }

    @Test
    void 휴대폰_조회시_회원번호가_숫자가_아니면_400으로_거절한다() throws Exception {
        mockMvc.perform(get("/internal/users/abc/phone")
                .header(ServiceTokenInterceptor.HEADER, TOKEN))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        verifyNoInteractions(service);
    }
}
