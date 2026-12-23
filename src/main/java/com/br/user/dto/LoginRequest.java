package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * API-USR-11 일반 로그인(ID/PW) 요청 DTO.
 * 비밀번호 앞뒤 공백은 임의로 제거하지 않으며, 아이디만 서비스에서 앞뒤 공백을 정리한다.
 */
public record LoginRequest(
    @NotBlank(message = "아이디를 입력해 주세요.")
    String loginId,
    @NotBlank(message = "비밀번호를 입력해 주세요.")
    String password
) {
}
