package com.br.user.dto;

/**
 * API-USR-16: 공용 본인인증 확인 토큰 발급 응답 (200 OK).
 */
public record IdentityVerificationTokenResponse(
    String verificationToken,
    String name,
    String birthDateMasked,
    String phoneMasked
) {
    @Override
    public String toString() {
        return "IdentityVerificationTokenResponse[verificationToken=****, name=****, birthDateMasked="
            + birthDateMasked + ", phoneMasked=" + phoneMasked + "]";
    }
}
