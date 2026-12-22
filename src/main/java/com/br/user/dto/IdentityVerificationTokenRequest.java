package com.br.user.dto;

import com.br.user.entity.IdentityVerificationPurpose;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * API-USR-16: 공용 본인인증 확인 토큰 발급 요청.
 */
public record IdentityVerificationTokenRequest(
    @NotBlank(message = "본인인증 ID는 필수입니다.")
    @Size(max = 128, message = "본인인증 ID 형식이 올바르지 않습니다.")
    String identityVerificationId,

    @NotNull(message = "본인인증 용도는 필수입니다.")
    IdentityVerificationPurpose purpose,

    @Size(max = 50, message = "아이디 형식이 올바르지 않습니다.")
    String loginId
) {
}
