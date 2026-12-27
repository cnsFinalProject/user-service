package com.br.user.controller;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.error.BusinessException;
import com.br.common.error.GlobalExceptionHandler;
import com.br.common.web.CommonWebConfig;
import com.br.common.web.ServiceTokenInterceptor;
import com.br.user.dto.AdminUserDetailItem;
import com.br.user.dto.AdminUserDetailResponse;
import com.br.user.dto.AdminUserSearchResponse;
import com.br.user.dto.AdminUserStatsResponse;
import com.br.user.dto.AdminUserSummaryItem;
import com.br.user.service.InternalAdminUserService;
import com.br.user.service.UserErrorCode;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(InternalAdminUserController.class)
@Import({GlobalExceptionHandler.class, CommonWebConfig.class})
@TestPropertySource(properties = "SERVICE_TOKEN=" + InternalAdminUserControllerTest.TEST_SERVICE_TOKEN)
@DisplayName("INT-USR-06·07 관리자 내부 회원 조회·통계 컨트롤러 검증 테스트")
class InternalAdminUserControllerTest {

    static final String TEST_SERVICE_TOKEN = "test-admin-service-token";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private InternalAdminUserService internalAdminUserService;

    @Test
    void q와_userId가_모두_없거나_동시에_들어오면_400_VALIDATION_FAILED를_반환한다() throws Exception {
        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                .param("q", "baro").param("userId", "10"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                .param("q", "baro").param("userId", ""))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                .param("userId", "0"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                .param("userId", "abc"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                .param("userId", "-1"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                .param("userId", ""))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                .param("userId", "9223372036854775808"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void q_검색_성공시_200_OK와_items_및_no_store를_반환한다() throws Exception {
        Instant createdAt = Instant.parse("2026-12-20T01:00:00Z");
        when(internalAdminUserService.searchUsers("baro2026")).thenReturn(
            new AdminUserSearchResponse(List.of(
                new AdminUserSummaryItem(10L, "ba******", "홍*동", "010-****-5678", "ACTIVE", true, true, createdAt)
            ))
        );

        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                .param("q", "baro2026"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].userId").value(10))
            .andExpect(jsonPath("$.items[0].loginIdMasked").value("ba******"));
    }

    @Test
    void userId_상세_조회_성공시_200_OK와_member_및_no_store를_반환한다() throws Exception {
        Instant createdAt = Instant.parse("2026-12-20T01:00:00Z");
        when(internalAdminUserService.getUserDetail(10L)).thenReturn(
            new AdminUserDetailResponse(
                new AdminUserDetailItem(
                    10L, "ba******", "홍*동", "010-****-5678", "ACTIVE",
                    true, true, false, null, null, createdAt
                )
            )
        );

        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                .param("userId", "10"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.member.userId").value(10))
            .andExpect(jsonPath("$.member.pinLocked").value(false))
            .andExpect(jsonPath("$.member.signupStep").doesNotExist());
    }

    @Test
    void userId_미존재시_404_MEMBER_NOT_FOUND를_반환한다() throws Exception {
        when(internalAdminUserService.getUserDetail(999L))
            .thenThrow(new BusinessException(UserErrorCode.MEMBER_NOT_FOUND));

        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                .param("userId", "999"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
    }

    @Test
    void INT_USR_07_통계_조회시_200_OK와_members_및_no_store를_반환한다() throws Exception {
        when(internalAdminUserService.getUserStats()).thenReturn(new AdminUserStatsResponse(42L));

        mockMvc.perform(get("/internal/admin/users/stats")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.members").value(42));
    }
}
