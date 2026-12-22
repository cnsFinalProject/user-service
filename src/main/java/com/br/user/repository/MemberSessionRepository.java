package com.br.user.repository;

import java.time.Duration;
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
    private static final String MEMBER_LIFECYCLE_LOCK_KEY_PREFIX = "member:lifecycle:lock:";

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
     * API-USR-05 ONBOARDING 세션 저장: 이미 정식 USER 세션으로 승격된 경우 덮어쓰지 않고 거절(0)한다.
     * KEYS: [1] session:{memberSn}
     * ARGV: [1] sid, [2] refreshTokenHash, [3] expiresAtEpochMillis
     */
    static final DefaultRedisScript<Long> SAVE_ONBOARDING_IF_NOT_USER_SCRIPT = new DefaultRedisScript<>(
        """
        local currentType = redis.call('hget', KEYS[1], 'tokenType')
        if currentType == 'USER' then
            return 0
        end
        redis.call('hset', KEYS[1], 'sid', ARGV[1], 'refreshTokenHash', ARGV[2], 'tokenType', 'ONBOARDING')
        redis.call('pexpireat', KEYS[1], tonumber(ARGV[3]))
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

    /**
     * 회원 생애주기 분산 락 해제: 소유자 토큰이 일치할 때만 안전하게 삭제(Compare-And-Delete)한다.
     * KEYS: [1] member:lifecycle:lock:{memberSn}
     * ARGV: [1] lockToken
     */
    static final DefaultRedisScript<Long> RELEASE_MEMBER_LIFECYCLE_LOCK_SCRIPT = new DefaultRedisScript<>(
        """
        if redis.call('get', KEYS[1]) == ARGV[1] then
            return redis.call('del', KEYS[1])
        end
        return 0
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
     * ONBOARDING 세션을 저장한다. 이미 정식 USER 세션이 존재하면 덮어쓰지 않고 false를 반환한다.
     */
    public boolean saveOnboardingSessionIfNotUser(
        Long memberSn,
        String sessionId,
        String refreshTokenHash,
        Instant expiresAt,
        Instant now
    ) {
        if (expiresAt == null || now == null || !expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("세션 만료 시각은 현재 시각 이후여야 합니다.");
        }
        Long saved = stringRedisTemplate.execute(
            SAVE_ONBOARDING_IF_NOT_USER_SCRIPT,
            List.of(SESSION_KEY_PREFIX + memberSn),
            sessionId,
            refreshTokenHash,
            String.valueOf(expiresAt.toEpochMilli())
        );
        return Long.valueOf(1L).equals(saved);
    }

    /**
     * 현재 요청의 ONBOARDING 세션(sid, tokenType)이 활성 상태인지 단일 HMGET으로 원자 확인한다.
     */
    public boolean isOnboardingSessionActive(Long memberSn, String expectedOnboardingSid) {
        if (expectedOnboardingSid == null || expectedOnboardingSid.isBlank()) {
            return false;
        }
        String key = SESSION_KEY_PREFIX + memberSn;
        List<Object> values = stringRedisTemplate.opsForHash().multiGet(key, List.of("sid", "tokenType"));
        if (values == null || values.size() != 2) {
            return false;
        }
        return expectedOnboardingSid.equals(values.get(0)) && "ONBOARDING".equals(values.get(1));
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

    /**
     * 동일 회원의 ONBOARDING 세션 재발급(API-USR-05)과 가입 완료·USER 승격(API-USR-08)을
     * 직렬화하기 위한 단기 분산 락을 획득한다.
     */
    public boolean acquireMemberLifecycleLock(Long memberSn, String lockToken, Duration lockTtl) {
        if (lockToken == null || lockToken.isBlank()) {
            throw new IllegalArgumentException("락 토큰은 비어 있을 수 없습니다.");
        }
        if (lockTtl == null || lockTtl.toMillis() <= 0) {
            throw new IllegalArgumentException("락 TTL은 0보다 커야 합니다.");
        }
        Boolean acquired = stringRedisTemplate.opsForValue().setIfAbsent(
            MEMBER_LIFECYCLE_LOCK_KEY_PREFIX + memberSn,
            lockToken,
            lockTtl
        );
        return Boolean.TRUE.equals(acquired);
    }

    /**
     * 현재 요청이 회원 생애주기 락 소유권을 여전히 보유 중인지 확인한다.
     */
    public boolean isMemberLifecycleLockHeldBy(Long memberSn, String lockToken) {
        if (lockToken == null || lockToken.isBlank()) {
            return false;
        }
        String current = stringRedisTemplate.opsForValue().get(MEMBER_LIFECYCLE_LOCK_KEY_PREFIX + memberSn);
        return lockToken.equals(current);
    }

    /**
     * 소유자 토큰이 일치할 때만 회원 생애주기 락을 안전하게 해제한다.
     */
    public boolean releaseMemberLifecycleLock(Long memberSn, String lockToken) {
        if (lockToken == null || lockToken.isBlank()) {
            return false;
        }
        Long released = stringRedisTemplate.execute(
            RELEASE_MEMBER_LIFECYCLE_LOCK_SCRIPT,
            List.of(MEMBER_LIFECYCLE_LOCK_KEY_PREFIX + memberSn),
            lockToken
        );
        return Long.valueOf(1L).equals(released);
    }
}
