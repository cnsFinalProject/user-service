package com.br.user.repository;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Valkey 기반 회원가입 30분 임시 예약 저장소.
 * API-USR-02(회원가입 시작)에서 아이디 점유와 가입 요청 상세를 단일 Lua 스크립트로 원자 저장하고,
 * API-USR-01(중복 확인)에서 아이디 점유 여부를 조회한다.
 */
@Repository
@RequiredArgsConstructor
public class SignupReservationRepository {

    /**
     * 아이디 점유 키: {signup}:login-id:{loginId} -> signupId (TTL 30분).
     * ElastiCache Serverless(Cluster Mode)에서 Lua 다중 키 실행 시 CROSSSLOT을 피하기 위해
     * 동일 해시 태그({signup})를 사용한다.
     */
    private static final String LOGIN_ID_KEY_PREFIX = "{signup}:login-id:";

    /** 가입 요청 상세 JSON 키: {signup}:req:{signupId} -> JSON({loginId, passwordHash, refreshTokenHash, expiresAt}) */
    private static final String REQUEST_KEY_PREFIX = "{signup}:req:";

    /**
     * 아이디 점유(SET NX PX)와 가입 요청 상세 저장(SET PX)을 한 번에 원자적으로 실행하는 Lua 스크립트.
     * 둘 다 성공하면 1, 이미 다른 요청이 아이디를 선점 중이면 0을 반환한다.
     */
    static final DefaultRedisScript<Long> RESERVE_SIGNUP_SCRIPT = new DefaultRedisScript<>(
        """
        if redis.call('set', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[3]) then
            redis.call('set', KEYS[2], ARGV[2], 'PX', ARGV[3])
            return 1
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
     * 단일 Lua 스크립트로 아이디 선점(SET NX PX)과 가입 요청 상세 JSON 저장(SET PX)을 원자적으로 수행한다.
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
        if (ttl == null || ttl.toMillis() <= 0) {
            throw new IllegalArgumentException("회원가입 예약 TTL은 0보다 커야 합니다.");
        }

        String loginIdKey = LOGIN_ID_KEY_PREFIX + loginId;
        String requestKey = REQUEST_KEY_PREFIX + signupId;
        String payloadJson = jsonMapper.writeValueAsString(
            new SignupReservationPayload(loginId, passwordHash, refreshTokenHash, expiresAt.toString())
        );

        Long result = stringRedisTemplate.execute(
            RESERVE_SIGNUP_SCRIPT,
            List.of(loginIdKey, requestKey),
            signupId,
            payloadJson,
            String.valueOf(ttl.toMillis())
        );
        return Long.valueOf(1L).equals(result);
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
