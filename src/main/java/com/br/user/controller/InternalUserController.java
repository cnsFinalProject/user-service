package com.br.user.controller;

import com.br.user.dto.InternalTransferAccountResponse;
import com.br.user.dto.InternalUserLookupResponse;
import com.br.user.dto.InternalUserPhoneResponse;
import com.br.user.dto.InternalUserSummaryResponse;
import com.br.user.service.InternalUserQueryService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 내부 서비스 간 회원 조회 HTTP 진입점.
 *
 * <p>{@code /internal/**} 경로는 Gateway에서 외부 차단되며 {@code common-web}의
 * {@code ServiceTokenInterceptor}가 {@code X-Service-Token} 헤더를 검증한다.
 */
@RestController
@RequestMapping("/internal/users")
@RequiredArgsConstructor
public class InternalUserController {

    private final InternalUserQueryService internalUserQueryService;

    @Operation(summary = "INT-USR-01 / F-CTR-03·06·17 당사자 요약 및 가입 단계 조회")
    @GetMapping("/{userId}/summary")
    public ResponseEntity<InternalUserSummaryResponse> getUserSummary(@PathVariable long userId) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(internalUserQueryService.getUserSummary(userId));
    }

    @Operation(summary = "INT-USR-02 / F-CTR-07 로그인 아이디로 초대 대상 조회")
    @GetMapping("/by-login-id/{loginId}")
    public ResponseEntity<InternalUserLookupResponse> findUserByLoginId(@PathVariable String loginId) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(internalUserQueryService.findUserByLoginId(loginId));
    }

    @Operation(summary = "INT-USR-05 / F-TR-02·04 송금용 주계좌 조회")
    @GetMapping("/{userId}/transfer-account")
    public ResponseEntity<InternalTransferAccountResponse> getTransferAccount(@PathVariable long userId) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(internalUserQueryService.getTransferAccount(userId));
    }

    @Operation(summary = "INT-USR-08 / F-NTF-08-3 카카오톡 발송용 · 차용증 작성용(contract) 휴대폰 번호 조회")
    @GetMapping("/{userId}/phone")
    public ResponseEntity<InternalUserPhoneResponse> getUserPhone(@PathVariable long userId) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(internalUserQueryService.getUserPhone(userId));
    }
}
