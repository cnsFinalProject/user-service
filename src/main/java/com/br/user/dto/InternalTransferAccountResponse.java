package com.br.user.dto;

/**
 * INT-USR-05 송금용 주계좌 조회 응답 DTO (WBS 3.2.6.3).
 *
 * <p>계좌 식별자(핀테크이용번호·은행코드)와 예금주 실명은 로그에 남기지 않도록
 * {@link #toString()}에서 모든 필드를 제외한다.
 */
public record InternalTransferAccountResponse(
    String fintechUseNum,
    String bankCode,
    String holderName
) {
    @Override
    public String toString() {
        return "InternalTransferAccountResponse[***]";
    }
}
