package com.br.user.dto;

/** INT-USR-08 카카오톡 발송용 · 차용증 작성용(contract) 휴대폰 번호 조회 응답. */
public record InternalUserPhoneResponse(String phone) {
    @Override
    public String toString() {
        return "InternalUserPhoneResponse[***]";
    }
}
