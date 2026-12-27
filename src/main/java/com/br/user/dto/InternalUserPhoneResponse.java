package com.br.user.dto;

/** INT-USR-08 카카오톡 발송용 휴대폰 번호 조회 응답. */
public record InternalUserPhoneResponse(String phone) {
    @Override
    public String toString() {
        return "InternalUserPhoneResponse[***]";
    }
}
