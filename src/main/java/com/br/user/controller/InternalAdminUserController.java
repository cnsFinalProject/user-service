package com.br.user.controller;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.AdminUserDetailResponse;
import com.br.user.dto.AdminUserSearchResponse;
import com.br.user.dto.AdminUserStatsResponse;
import com.br.user.service.InternalAdminUserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * admin-service 전용 내부 회원 조회(INT-USR-06) 및 가입 회원 수 통계(INT-USR-07) 컨트롤러 (WBS 3.2.6.4).
 * /internal/** 경로는 common ServiceTokenInterceptor(X-Service-Token)로 보호된다.
 */
@RestController
@RequestMapping("/internal/admin/users")
@RequiredArgsConstructor
public class InternalAdminUserController {

    private final InternalAdminUserService internalAdminUserService;

    @Operation(
        summary = "INT-USR-06 / F-ADM-03 관리자 회원 검색(q) 및 상세(userId) 내부 조회",
        responses = @ApiResponse(
            responseCode = "200",
            content = @Content(schema = @Schema(oneOf = {AdminUserSearchResponse.class, AdminUserDetailResponse.class}))
        )
    )
    @GetMapping
    public ResponseEntity<?> queryUsers(
        @RequestParam(value = "q", required = false) String q,
        @RequestParam(value = "userId", required = false) String rawUserId
    ) {
        boolean hasQuery = q != null;
        boolean hasUserId = rawUserId != null;
        if (hasQuery == hasUserId) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
        if (hasQuery) {
            return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(internalAdminUserService.searchUsers(q));
        }
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(internalAdminUserService.getUserDetail(parsePositiveUserId(rawUserId)));
    }

    private static Long parsePositiveUserId(String rawUserId) {
        if (rawUserId == null || rawUserId.isBlank()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
        try {
            long parsed = Long.parseLong(rawUserId.strip());
            if (parsed <= 0) {
                throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
    }

    @Operation(summary = "INT-USR-07 / F-ADM-02 관리자 가입 회원 수 내부 통계 조회")
    @GetMapping("/stats")
    public ResponseEntity<AdminUserStatsResponse> getUserStats() {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(internalAdminUserService.getUserStats());
    }
}
