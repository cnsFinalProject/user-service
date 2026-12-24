package com.br.user.dto;

import com.br.user.entity.MemberStatus;

/**
 * INT-USR-02 로그인 아이디 기반 초대 대상 조회 응답 DTO.
 */
public record InternalUserLookupResponse(
    Long userId,
    String nameMasked,
    String phoneLast4,
    MemberStatus status
) {
    @Override
    public String toString() {
        return "InternalUserLookupResponse[userId=" + userId + ", status=" + status + "]";
    }
}
