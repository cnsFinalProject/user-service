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

    /**
     * API-USR-08 세션 승격: 현재 session:{memberSn}의 sid와 tokenType=ONBOARDING이 일치할 때만
     * 새 USER 세션으로 원자 교체(CAS)한다. 동시 로그인·로그아웃으로 변경된 세션을 덮어쓰지 않는다.
     * KEYS: [1] session:{memberSn}
     * ARGV: [1] expectedOnboardingSid, [2] newUserSid, [3] newRefreshTokenHash, [4] expiresAtEpochMillis
     */
    static final DefaultRedisScript<Long> PROMOTE_ONBOARDING_TO_USER_SCRIPT = new DefaultRedisScript<>(
        """
        local currentSid = redis.call('hget', KEYS[1], 'sid')
        local currentType = redis.call('hget', KEYS[1], 'tokenType')
        if currentSid ~= ARGV[1] or currentType ~= 'ONBOARDING' then
            return 0
        end
        redis.call('hset', KEYS[1], 'sid', ARGV[2], 'refreshTokenHash', ARGV[3], 'tokenType', 'USER')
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

    /**
     * DB 트랜잭션 진입 전 현재 요청의 ONBOARDING 세션(sid)이 활성 상태인지 사전 확인한다.
     */
    public boolean isOnboardingSessionActive(Long memberSn, String expectedOnboardingSid) {
        if (expectedOnboardingSid == null || expectedOnboardingSid.isBlank()) {
            return false;
        }
        String key = SESSION_KEY_PREFIX + memberSn;
        Object currentSid = stringRedisTemplate.opsForHash().get(key, "sid");
        Object currentType = stringRedisTemplate.opsForHash().get(key, "tokenType");
        return expectedOnboardingSid.equals(currentSid) && "ONBOARDING".equals(currentType);
    }

    /**
     * 기존 ONBOARDING 세션(sid)이 여전히 일치할 때만 USER 세션으로 원자 승격한다.
     *
     * @return 승격 성공 시 true, 동시 로그인·로그아웃으로 세션이 이미 바뀌었으면 false
     */
    public boolean promoteOnboardingToUser(
        Long memberSn,
        String expectedOnboardingSid,
        String newUserSessionId,
        String newRefreshTokenHash,
        Instant expiresAt,
        Instant now
    ) {
        if (expectedOnboardingSid == null || expectedOnboardingSid.isBlank()) {
            return false;
        }
        if (expiresAt == null || now == null || !expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("세션 만료 시각은 현재 시각 이후여야 합니다.");
        }
        Long promoted = stringRedisTemplate.execute(
            PROMOTE_ONBOARDING_TO_USER_SCRIPT,
            List.of(SESSION_KEY_PREFIX + memberSn),
            expectedOnboardingSid,
            newUserSessionId,
            newRefreshTokenHash,
            String.valueOf(expiresAt.toEpochMilli())
        );
        return Long.valueOf(1L).equals(promoted);
    }
}
