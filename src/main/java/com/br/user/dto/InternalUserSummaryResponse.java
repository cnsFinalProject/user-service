package com.br.user.dto;

import com.br.user.entity.MemberStatus;
import java.time.LocalDate;

/**
 * INT-USR-01 당사자 정보 및 가입 단계 요약 응답 DTO.
 *
 * <p>실명·생년월일·마스킹 휴대폰·로그인 아이디가 포함되므로 {@link #toString()}에서 개인정보를 제외한다.
 */
public record InternalUserSummaryResponse(
    String name,
    LocalDate birthDate,
    String phoneMasked,
    String loginId,
    MemberStatus status,
    boolean primaryAccountSet,
    boolean pinSet
) {
    @Override
    public String toString() {
        return "InternalUserSummaryResponse[status=" + status
            + ", primaryAccountSet=" + primaryAccountSet
            + ", pinSet=" + pinSet + "]";
    }
}
