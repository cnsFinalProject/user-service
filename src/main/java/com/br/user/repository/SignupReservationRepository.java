package com.br.user.repository;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Valkey 기반 회원가입 30분 임시 예약 저장소.
 * API-USR-02(회원가입 시작)에서 아이디를 30분 TTL로 점유하고, API-USR-01(중복 확인)에서 점유 여부를 조회한다.
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class SignupReservationRepository {

    /** 아이디 점유 키: signup:login-id:{loginId} -> signupId (TTL 30분) */
    private static final String LOGIN_ID_KEY_PREFIX = "signup:login-id:";

    /** 가입 요청 상세 JSON 키: signup:req:{signupId} -> JSON({loginId, passwordHash, refreshTokenHash, expiresAt}) */
    private static final String REQUEST_KEY_PREFIX = "signup:req:";

    /** 현재 소유자(signupId)가 일치할 때만 아이디 점유 키를 삭제하는 원자적 Lua 스크립트 */
    static final DefaultRedisScript<Long> RELEASE_LOGIN_ID_SCRIPT = new DefaultRedisScript<>(
        """
        if redis.call('get', KEYS[1]) == ARGV[1] then
            return redis.call('del', KEYS[1])
        end
        return 0
        """,
        Long.class
    );

    private final StringRedisTemplate stringRedisTemplate;
    private final JsonMapper jsonMapper;

    /** 해당 아이디가 현재 다른 가입 요청에 의해 30분 임시 예약 중인지 확인한다. */
    public boolean existsReservedLoginId(String loginId) {
        return Boolean.TRUE.equals(stringRedisTemplate.hasKey(LOGIN_ID_KEY_PREFIX + loginId));
    }

    /**
     * SET NX EX로 아이디를 원자적으로 선점하고, 가입 요청 상세 JSON을 TTL과 함께 단일 SET 명령으로 저장한다.
     * 이미 다른 요청이 선점 중이면 false를 반환한다.
     */
    public boolean reserveSignup(
        String signupId,
        String loginId,
        String passwordHash,
        String refreshTokenHash,
        Instant expiresAt,
        Duration ttl
    ) {
        String loginIdKey = LOGIN_ID_KEY_PREFIX + loginId;
        Boolean acquired = stringRedisTemplate.opsForValue().setIfAbsent(loginIdKey, signupId, ttl);
        if (!Boolean.TRUE.equals(acquired)) {
            return false;
        }

        String requestKey = REQUEST_KEY_PREFIX + signupId;
        try {
            String payloadJson = jsonMapper.writeValueAsString(
                new SignupReservationPayload(loginId, passwordHash, refreshTokenHash, expiresAt.toString())
            );
            stringRedisTemplate.opsForValue().set(requestKey, payloadJson, ttl);
            return true;
        } catch (RuntimeException e) {
            // 요청 상세 저장 실패 시 현재 signupId 소유권이 유지된 경우에만 아이디 키를 회수한다
            try {
                stringRedisTemplate.execute(RELEASE_LOGIN_ID_SCRIPT, List.of(loginIdKey), signupId);
            } catch (RuntimeException cleanupException) {
                log.warn("회원가입 예약 롤백 중 아이디 점유 키 회수에 실패했습니다. signupId={}", signupId, cleanupException);
                e.addSuppressed(cleanupException);
            }
            throw e;
        }
    }

    /** Valkey에 JSON 문자열로 저장되는 가입 요청 상세 페이로드 */
    record SignupReservationPayload(
        String loginId,
        String passwordHash,
        String refreshTokenHash,
        String expiresAt
    ) {
    }
}
