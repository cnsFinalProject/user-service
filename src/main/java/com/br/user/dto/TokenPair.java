package com.br.user.dto;

/**
 * 액세스 토큰 + 리프레시 토큰 쌍 (API 명세 공통 TokenPair).
 * expiresIn은 액세스 토큰 만료까지의 초(seconds) 단위다.
 */
public record TokenPair(
    String accessToken,
    String refreshToken,
    long expiresIn
) {
}
