package com.br.user.dto;

/**
 * API-USR-02 회원가입 시작 응답 DTO.
 * 이 단계에서는 아직 USER(tb_mbr_m)를 생성하지 않으므로 userId·status 없이
 * 다음 단계(nextStep=TERMS)와 30분 유효한 가입 요청 전용 토큰(tokens)만 반환한다.
 */
public record SignupStartResponse(
    String nextStep,
    TokenPair tokens
) {
}
