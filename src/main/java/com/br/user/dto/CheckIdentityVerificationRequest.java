package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * INT-USR-04 서명자 포트원 본인인증 CI 대조 요청 DTO.
 */
public record CheckIdentityVerificationRequest(
    @NotBlank(message = "본인인증 ID는 필수입니다.")
    String identityVerificationId,

    @NotNull(message = "회원 ID는 필수입니다.")
    @Positive(message = "회원 ID는 양수여야 합니다.")
    Long userId
) {
}
