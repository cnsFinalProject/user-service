package com.br.user.dto;

/**
 * API-USR-06 주계좌 후보 조회 목적.
 * - SIGNUP: 가입 마무리(F1c, PENDING 회원 전용)
 * - CHANGE: 주계좌 변경(F10b, ACTIVE 회원 전용 · 현재 주계좌 제외)
 */
public enum AccountCandidatePurpose {
    SIGNUP,
    CHANGE;

    public static AccountCandidatePurpose fromRaw(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.strip()) {
            case "SIGNUP" -> SIGNUP;
            case "CHANGE" -> CHANGE;
            default -> null;
        };
    }
}
