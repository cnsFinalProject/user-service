package com.br.user.repository;

import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;

/**
 * Valkey 기반 단일 기기 회원 세션 저장소.
 *
 * <p>gateway-service의 {@code SessionCheck} 계약에 맞춰 {@code session:{memberSn}} 해시에
 * {@code sid}를 기록한다. {@code ONBOARDING}과 {@code USER} 모두 동일 키 규칙으로 한 계정 한 세션을 적용한다.
 */
@Repository
@RequiredArgsConstructor
public class MemberSessionRepository {

    private static final String SESSION_KEY_PREFIX = "session:";

    /**
     * 세션 해시 필드 저장(HSET)과 절대 만료 시각 설정(PEXPIREAT)을 단일 Lua로 원자 처리한다.
     * KEYS: [1] session:{memberSn}
     * ARGV: [1] sid, [2] refreshTokenHash, [3] tokenType, [4] expiresAtEpochMillis
     */
    static final DefaultRedisScript<Long> SAVE_SESSION_SCRIPT = new DefaultRedisScript<>(
        """
        redis.call('hset', KEYS[1], 'sid', ARGV[1], 'refreshTokenHash', ARGV[2], 'tokenType', ARGV[3])
        redis.call('pexpireat', KEYS[1], tonumber(ARGV[4]))
        return 1
        """,
        Long.class
    );

    private final StringRedisTemplate stringRedisTemplate;

    public void saveSession(
        Long memberSn,
        String sessionId,
        String refreshTokenHash,
        String tokenType,
        Instant expiresAt,
        Instant now
    ) {
        if (expiresAt == null || now == null || !expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("세션 만료 시각은 현재 시각 이후여야 합니다.");
        }
        stringRedisTemplate.execute(
            SAVE_SESSION_SCRIPT,
            List.of(SESSION_KEY_PREFIX + memberSn),
            sessionId,
            refreshTokenHash,
            tokenType,
            String.valueOf(expiresAt.toEpochMilli())
        );
    }
}
