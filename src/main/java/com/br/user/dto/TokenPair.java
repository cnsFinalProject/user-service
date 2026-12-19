package com.br.user.dto;

import java.time.Instant;

/**
 * 액세스 토큰 + 리프레시 토큰 쌍 (API 명세 공통 TokenPair).
 * 각 만료 시각은 UTC ISO-8601(Instant) 형식으로 내려간다.
 */
public record TokenPair(
    String accessToken,
    Instant accessTokenExpiresAt,
    String refreshToken,
    Instant refreshTokenExpiresAt
) {
}
