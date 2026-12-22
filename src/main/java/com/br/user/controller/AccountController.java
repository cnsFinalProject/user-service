package com.br.user.controller;

import com.br.user.dto.AccountCandidatesResponse;
import com.br.user.service.AccountCandidateService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 회원 계좌(API-USR-06 주계좌 후보 조회 등) HTTP 진입점.
 */
@RestController
@RequestMapping("/api/v1/me/accounts")
@RequiredArgsConstructor
public class AccountController {

    private final AccountCandidateService accountCandidateService;

    @Operation(summary = "API-USR-06 / F-USR-08-1 주계좌 후보 조회")
    @GetMapping("/candidates")
    public AccountCandidatesResponse listAccountCandidates(
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @RequestParam(value = "purpose", required = false) String purpose
    ) {
        return accountCandidateService.listCandidates(userId, purpose);
    }
}
