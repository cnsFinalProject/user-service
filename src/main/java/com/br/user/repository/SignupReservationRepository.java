package com.br.user.repository;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

/**
 * Valkey 기반 회원가입 30분 임시 예약 저장소.
 * API-USR-02(회원가입 시작)에서 아이디를 30분 TTL로 점유하고, API-USR-01(중복 확인)에서 점유 여부를 조회한다.
 */
@Repository
@RequiredArgsConstructor
public class SignupReservationRepository {

    /** 아이디 점유 키: signup:login-id:{loginId} -> signupId (TTL 30분) */
    private static final String LOGIN_ID_KEY_PREFIX = "signup:login-id:";

    /** 가입 요청 상세 해시 키: signup:req:{signupId} -> {loginId, passwordHash, refreshTokenHash, expiresAt} */
    private static final String REQUEST_KEY_PREFIX = "signup:req:";

    private final StringRedisTemplate stringRedisTemplate;

    /** 해당 아이디가 현재 다른 가입 요청에 의해 30분 임시 예약 중인지 확인한다. */
    public boolean existsReservedLoginId(String loginId) {
        return Boolean.TRUE.equals(stringRedisTemplate.hasKey(LOGIN_ID_KEY_PREFIX + loginId));
    }

    /**
     * SET NX EX로 아이디를 원자적으로 선점하고 가입 요청 해시를 저장한다.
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
            stringRedisTemplate.opsForHash().putAll(requestKey, Map.of(
                "loginId", loginId,
                "passwordHash", passwordHash,
                "refreshTokenHash", refreshTokenHash,
                "expiresAt", expiresAt.toString()
            ));
            stringRedisTemplate.expire(requestKey, ttl);
            return true;
        } catch (RuntimeException e) {
            // 요청 해시 저장 실패 시 선점한 아이디 키를 즉시 회수해 유령 예약을 막는다
            stringRedisTemplate.delete(loginIdKey);
            throw e;
        }
    }
}
