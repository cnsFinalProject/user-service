package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * API-USR-02 회원가입 시작 요청 DTO.
 * 아이디 형식은 입구(@Pattern)에서 검사하고, 비밀번호 정책(PASSWORD_POLICY)과 일치 여부(PASSWORD_CONFIRM_MISMATCH)는
 * 명세 전용 오류 코드를 내려주기 위해 SignupService에서 검증한다.
 */
public record SignupStartRequest(
    @NotBlank
    @Pattern(regexp = "^[a-z0-9]{4,20}$", message = "아이디는 4~20자의 영문 소문자와 숫자만 사용할 수 있습니다.")
    String loginId,
    @NotBlank
    String password,
    @NotBlank
    String passwordConfirm
) {
}
