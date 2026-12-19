package com.br.user.dto;

/**
 * API-USR-01 아이디 중복 확인 응답 DTO.
 * available이 true면 사용 가능, false면 이미 점유/예약 중이라 사용 불가.
 */
public record LoginIdAvailabilityResponse(
    boolean available
) {
}
