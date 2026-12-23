package com.br.user.repository;

import java.time.Duration;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;

/**
 * Valkey 기반 계정별 로그인 실패 횟수·잠금 저장소 (API-USR-11).
 *
 * <p>키는 원문 아이디 대신 HMAC-SHA256 해시({@code login:fail:{hmac}})를 사용한다.
 * 동시 요청이 임계치를 초과해 BCrypt 검증으로 몰리지 않도록, 검증 전에 단일 Lua로 시도 횟수를 원자 선점하고
 * 로그인 성공 시 카운터를 삭제(초기화)한다.
 */
@Repository
@RequiredArgsConstructor
public class LoginFailureRepository {

    private static final String KEY_PREFIX = "login:fail:";

    /**
     * 현재 실패 횟수가 maxFailures 미만일 때만 1 증가시키고, 15분 고정 윈도우 기준으로
     * 최초 증가(또는 TTL 누락) 시에만 TTL을 원자 설정한다.
     * 이미 임계치 이상이면 증가 없이 -1을 반환해 즉시 429 차단한다.
     *
     * KEYS: [1] login:fail:{subjectKey}
     * ARGV: [1] maxFailures, [2] windowTtlMillis
     * 반환: 증가 후 시도 횟수(1..maxFailures), 이미 임계치 초과 시 -1
     */
    static final DefaultRedisScript<Long> RESERVE_ATTEMPT_SCRIPT = new DefaultRedisScript<>(
        """
        local cur = tonumber(redis.call('get', KEYS[1]) or '0')
        local limit = tonumber(ARGV[1])
        if cur >= limit then
            return -1
        end
        local next = redis.call('incr', KEYS[1])
        if next == 1 or redis.call('pttl', KEYS[1]) < 0 then
            redis.call('pexpire', KEYS[1], tonumber(ARGV[2]))
        end
        return next
        """,
        Long.class
    );

    private final StringRedisTemplate stringRedisTemplate;

    /**
     * BCrypt 검증 전 로그인 시도 1회를 원자 선점한다.
     *
     * @return 선점 후 누적 시도 횟수(1..maxFailures), 이미 잠금 상태면 -1
     */
    public long reserveAttempt(String loginIdHmac, long maxFailures, Duration windowTtl) {
        if (maxFailures <= 0) {
            throw new IllegalArgumentException("최대 실패 허용 횟수는 1 이상이어야 합니다.");
        }
        if (windowTtl == null || windowTtl.toMillis() <= 0) {
            throw new IllegalArgumentException("실패 제한 TTL은 0보다 커야 합니다.");
        }
        Long result = stringRedisTemplate.execute(
            RESERVE_ATTEMPT_SCRIPT,
            List.of(KEY_PREFIX + loginIdHmac),
            String.valueOf(maxFailures),
            String.valueOf(windowTtl.toMillis())
        );
        return result != null ? result : -1L;
    }

    public void clearFailures(String loginIdHmac) {
        stringRedisTemplate.delete(KEY_PREFIX + loginIdHmac);
    }
}
