package com.br.user.dto;

/**
 * 클라이언트 노출용 본인 명의 계좌 보기 DTO.
 * 계좌번호 원문은 절대 포함하지 않고 서버 참조값(accountRef)과 마스킹 번호(maskedNumber)만 전달한다.
 */
public record AccountView(
    String accountRef,
    String bankCode,
    String bankName,
    String productName,
    String maskedNumber
) {
}
