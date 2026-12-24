package com.br.user.repository;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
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
     * deviceId가 비어 있지 않으면 함께 저장하고, 비어 있으면 기존 deviceId 잔존을 막기 위해 삭제한다.
     * KEYS: [1] session:{memberSn}
     * ARGV: [1] sid, [2] refreshTokenHash, [3] expiresAtEpochMillis, [4] deviceId
     */
    static final DefaultRedisScript<Long> SAVE_ONBOARDING_IF_NOT_USER_SCRIPT = new DefaultRedisScript<>(
        """
        local currentType = redis.call('hget', KEYS[1], 'tokenType')
        if currentType == 'USER' then
            return 0
        end
        redis.call('hset', KEYS[1], 'sid', ARGV[1], 'refreshTokenHash', ARGV[2], 'tokenType', 'ONBOARDING')
        if ARGV[4] ~= '' then
            redis.call('hset', KEYS[1], 'deviceId', ARGV[4])
        else
            redis.call('hdel', KEYS[1], 'deviceId')
        end
        redis.call('pexpireat', KEYS[1], tonumber(ARGV[3]))
        return 1
        """,
        Long.class
    );

    /**
     * API-USR-08 세션 승격: 현재 session:{memberSn}의 sid와 tokenType=ONBOARDING이 일치할 때만
     * 새 USER 세션으로 원자 교체(CAS)한다. 동시 로그인·로그아웃으로 변경된 세션을 덮어쓰지 않는다.
     * deviceId가 비어 있지 않으면 갱신하고, 비어 있으면 기존 ONBOARDING 세션의 deviceId를 승계한다.
     * KEYS: [1] session:{memberSn}
     * ARGV: [1] expectedOnboardingSid, [2] newUserSid, [3] newRefreshTokenHash, [4] expiresAtEpochMillis, [5] deviceId
     */
    static final DefaultRedisScript<Long> PROMOTE_ONBOARDING_TO_USER_SCRIPT = new DefaultRedisScript<>(
        """
        local currentSid = redis.call('hget', KEYS[1], 'sid')
        local currentType = redis.call('hget', KEYS[1], 'tokenType')
        if currentSid ~= ARGV[1] or currentType ~= 'ONBOARDING' then
            return 0
        end
        redis.call('hset', KEYS[1], 'sid', ARGV[2], 'refreshTokenHash', ARGV[3], 'tokenType', 'USER')
        if ARGV[5] ~= '' then
            redis.call('hset', KEYS[1], 'deviceId', ARGV[5])
        end
        redis.call('pexpireat', KEYS[1], tonumber(ARGV[4]))
        return 1
        """,
        Long.class
    );

    /**
     * API-USR-11 · API-USR-14 로그인 세션 조건부 교체(CAS):
     * 기존 sid가 예상값(없으면 빈 문자열)과 일치하고, ONBOARDING 요청이 기존 USER 세션을 덮어쓰지 않을 때만
     * 새 세션 해시(sid, refreshTokenHash, tokenType, deviceId)와 절대 만료 시각(PEXPIREAT)을 원자 교체한다.
     *
     * KEYS: [1] session:{memberSn}
     * ARGV: [1] expectedPrevSid, [2] newSid, [3] newRefreshTokenHash,
     *       [4] newTokenType, [5] newDeviceId, [6] expiresAtEpochMillis
     * 반환: 1 성공, 0 기존 sid 불일치(동시 변경), -1 ONBOARDING이 USER 세션 덮어쓰기 시도
     */
    static final DefaultRedisScript<Long> REPLACE_SESSION_CAS_SCRIPT = new DefaultRedisScript<>(
        """
        local curSid = redis.call('hget', KEYS[1], 'sid') or ''
        local curType = redis.call('hget', KEYS[1], 'tokenType') or ''
        if curSid ~= ARGV[1] then
            return 0
        end
        if ARGV[4] == 'ONBOARDING' and curType == 'USER' then
            return -1
        end
        redis.call('hset', KEYS[1], 'sid', ARGV[2], 'refreshTokenHash', ARGV[3], 'tokenType', ARGV[4])
        if ARGV[5] ~= '' then
            redis.call('hset', KEYS[1], 'deviceId', ARGV[5])
        else
            redis.call('hdel', KEYS[1], 'deviceId')
        end
        redis.call('pexpireat', KEYS[1], tonumber(ARGV[6]))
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

    /** 유형을 먼저 확인해 승격된 세션을 다른 기기의 로그인으로 분류하지 않는다. */
    static final DefaultRedisScript<Long> ROTATE_REFRESH_TOKEN_CAS_SCRIPT = new DefaultRedisScript<>(
        """
        local curSid = redis.call('hget', KEYS[1], 'sid') or ''
        if curSid == '' then
            return 0
        end
        if redis.call('hget', KEYS[1], 'tokenType') ~= ARGV[3] then
            return -1
        end
        if curSid ~= ARGV[1] then
            return -2
        end
        if redis.call('hget', KEYS[1], 'refreshTokenHash') ~= ARGV[2] then
            return -3
        end
        redis.call('hset', KEYS[1], 'refreshTokenHash', ARGV[4])
        redis.call('pexpireat', KEYS[1], tonumber(ARGV[5]))
        return 1
        """,
        Long.class
    );

    static final DefaultRedisScript<Long> DELETE_SESSION_IF_SID_MATCHES_SCRIPT = new DefaultRedisScript<>(
        """
        if redis.call('hget', KEYS[1], 'sid') == ARGV[1] then
            return redis.call('del', KEYS[1])
        end
        return 0
        """,
        Long.class
    );

    /**
     * 회원의 현재 활성 세션을 조건 없이 원자 삭제하고, 직전에 존재했던 세션 스냅샷(sid, tokenType, deviceId)을 반환한다.
     * 비밀번호 재설정(API-USR-18)·회원 탈퇴·관리자 정지 등 계정 전체 세션 강제 종료에 사용한다.
     * KEYS: [1] session:{memberSn}
     */
    @SuppressWarnings("rawtypes")
    static final DefaultRedisScript<List> DELETE_SESSION_AND_RETURN_SNAPSHOT_SCRIPT = new DefaultRedisScript<>(
        """
        local vals = redis.call('hmget', KEYS[1], 'sid', 'tokenType', 'deviceId')
        redis.call('del', KEYS[1])
        if not vals[1] or vals[1] == '' then
            return {}
        end
        return {vals[1], vals[2] or '', vals[3] or ''}
        """,
        List.class
    );

    private final StringRedisTemplate stringRedisTemplate;

    /** @return 성공 1, 세션 없음 0, 유형 불일치 -1, 세션 교체 -2, 토큰 해시 불일치 -3 */
    public long rotateRefreshTokenCas(
        Long memberSn,
        String expectedSid,
        String expectedOldRefreshTokenHash,
        String expectedTokenType,
        String newRefreshTokenHash,
        Instant expiresAt
    ) {
        Long result = stringRedisTemplate.execute(
            ROTATE_REFRESH_TOKEN_CAS_SCRIPT,
            List.of(SESSION_KEY_PREFIX + memberSn),
            expectedSid,
            expectedOldRefreshTokenHash,
            expectedTokenType,
            newRefreshTokenHash,
            String.valueOf(expiresAt.toEpochMilli())
        );
        return result != null ? result : 0L;
    }

    public boolean deleteSessionIfSidMatches(Long memberSn, String expectedSid) {
        if (expectedSid == null || expectedSid.isBlank()) {
            return false;
        }
        Long result = stringRedisTemplate.execute(
            DELETE_SESSION_IF_SID_MATCHES_SCRIPT,
            List.of(SESSION_KEY_PREFIX + memberSn),
            expectedSid
        );
        return Long.valueOf(1L).equals(result);
    }

    /**
     * 회원의 활성 세션 키({@code session:{memberSn}})를 조건 없이 원자 삭제하고,
     * 직전에 활성 세션이 있었다면 스냅샷(sid, tokenType, deviceId)을 반환한다.
     */
    public Optional<SessionSnapshot> deleteSession(Long memberSn) {
        List<?> result = stringRedisTemplate.execute(
            DELETE_SESSION_AND_RETURN_SNAPSHOT_SCRIPT,
            List.of(SESSION_KEY_PREFIX + memberSn)
        );
        if (result == null || result.size() < 3 || result.get(0) == null) {
            return Optional.empty();
        }
        String sid = String.valueOf(result.get(0));
        if (sid.isBlank()) {
            return Optional.empty();
        }
        String tokenType = result.get(1) != null ? String.valueOf(result.get(1)) : "";
        String deviceId = result.get(2) != null ? String.valueOf(result.get(2)) : "";
        return Optional.of(new SessionSnapshot(sid, tokenType, deviceId));
    }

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
     * ONBOARDING 세션을 저장한다(deviceId 미지정 하위 호환 오버로드).
     */
    public boolean saveOnboardingSessionIfNotUser(
        Long memberSn,
        String sessionId,
        String refreshTokenHash,
        Instant expiresAt,
        Instant now
    ) {
        return saveOnboardingSessionIfNotUser(memberSn, sessionId, refreshTokenHash, null, expiresAt, now);
    }

    /**
     * ONBOARDING 세션을 저장한다. 이미 정식 USER 세션이 존재하면 덮어쓰지 않고 false를 반환한다.
     */
    public boolean saveOnboardingSessionIfNotUser(
        Long memberSn,
        String sessionId,
        String refreshTokenHash,
        String deviceId,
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
            String.valueOf(expiresAt.toEpochMilli()),
            normalizeDeviceId(deviceId)
        );
        return Long.valueOf(1L).equals(saved);
    }

    /**
     * 현재 회원의 활성 세션 스냅샷(sid, tokenType, deviceId)을 단일 HMGET으로 원자 조회한다.
     */
    public Optional<SessionSnapshot> findSession(Long memberSn) {
        String key = SESSION_KEY_PREFIX + memberSn;
        List<Object> values = stringRedisTemplate.opsForHash().multiGet(key, List.of("sid", "tokenType", "deviceId"));
        if (values == null || values.size() != 3 || values.get(0) == null) {
            return Optional.empty();
        }
        String sid = String.valueOf(values.get(0));
        if (sid.isBlank()) {
            return Optional.empty();
        }
        String tokenType = values.get(1) != null ? String.valueOf(values.get(1)) : "";
        String deviceId = values.get(2) != null ? String.valueOf(values.get(2)) : "";
        return Optional.of(new SessionSnapshot(sid, tokenType, deviceId));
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
     * 기존 ONBOARDING 세션(sid)이 여전히 일치할 때만 USER 세션으로 원자 승격한다(하위 호환 오버로드).
     */
    public boolean promoteOnboardingToUser(
        Long memberSn,
        String expectedOnboardingSid,
        String newUserSessionId,
        String newRefreshTokenHash,
        Instant expiresAt,
        Instant now
    ) {
        return promoteOnboardingToUser(
            memberSn,
            expectedOnboardingSid,
            newUserSessionId,
            newRefreshTokenHash,
            null,
            expiresAt,
            now
        );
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
        String deviceId,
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
            String.valueOf(expiresAt.toEpochMilli()),
            normalizeDeviceId(deviceId)
        );
        return Long.valueOf(1L).equals(promoted);
    }

    /**
     * 기존 sid가 예상값과 일치할 때만 새 세션으로 원자 교체(CAS)한다.
     *
     * @return 1 성공, 0 기존 sid 불일치(동시 변경), -1 ONBOARDING이 기존 USER 세션 덮어쓰기 시도
     */
    public long replaceSessionCas(
        Long memberSn,
        String expectedPreviousSid,
        String newSessionId,
        String newRefreshTokenHash,
        String newTokenType,
        String newDeviceId,
        Instant expiresAt,
        Instant now
    ) {
        if (expiresAt == null || now == null || !expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("세션 만료 시각은 현재 시각 이후여야 합니다.");
        }
        Long result = stringRedisTemplate.execute(
            REPLACE_SESSION_CAS_SCRIPT,
            List.of(SESSION_KEY_PREFIX + memberSn),
            normalizeOptional(expectedPreviousSid),
            newSessionId,
            newRefreshTokenHash,
            newTokenType,
            normalizeDeviceId(newDeviceId),
            String.valueOf(expiresAt.toEpochMilli())
        );
        return result != null ? result : 0L;
    }

    /**
     * 동일 회원의 ONBOARDING 재발급(API-USR-05)·가입 완료(API-USR-08)·로그인(API-USR-11·14)을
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

    private static final int MAX_DEVICE_ID_LENGTH = 128;

    private static String normalizeOptional(String value) {
        return value == null ? "" : value.strip();
    }

    /**
     * 가입(API-USR-05·08)과 로그인(API-USR-11·14) 전 경로에서 동일한 deviceId 정규화 규칙을 적용한다.
     */
    public static String normalizeDeviceId(String rawDeviceId) {
        if (rawDeviceId == null) {
            return "";
        }
        String stripped = rawDeviceId.strip();
        return stripped.length() > MAX_DEVICE_ID_LENGTH
            ? stripped.substring(0, MAX_DEVICE_ID_LENGTH).stripTrailing()
            : stripped;
    }

    public record SessionSnapshot(
        String sid,
        String tokenType,
        String deviceId
    ) {
    }
}
