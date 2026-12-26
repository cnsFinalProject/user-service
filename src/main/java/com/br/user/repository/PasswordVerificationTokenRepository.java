package com.br.user.repository;

import com.br.user.dto.PasswordVerificationPurpose;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;

/**
 * Valkey 기반 비밀번호 확인 1회용 토큰 저장소 (API-USR-24 · API-USR-21 · API-USR-22).
 *
 * <p>본인인증 확인 토큰({@link VerificationTokenRepository})과 키 공간을 완전히 분리하고,
 * ElastiCache Serverless(Cluster Mode) 호환을 위해 회원별 해시 태그({@code pwd-verify:{userId}:...})를 사용한다.
 * 또한 세대(generation) 카운터를 두어 비밀번호 변경·재설정·탈퇴 시 남아 있던 미사용 토큰을 일괄 무효화한다.
 */
@Repository
@RequiredArgsConstructor
public class PasswordVerificationTokenRepository {

    private static final String TOKEN_PREFIX = "pvt_";
    private static final int TOKEN_RANDOM_BYTES = 32;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /**
     * 현재 회원의 비밀번호 확인 토큰 세대(gen)가 예상 세대와 일치할 때만 새 토큰 Hash를 원자 저장한다.
     * KEYS: [1] pwd-verify:{userId}:token:{tokenHash}, [2] pwd-verify:{userId}:gen
     * ARGV: [1] purpose, [2] expiresAtEpochMs, [3] ttlMs, [4] expectedGen
     */
    static final DefaultRedisScript<Long> ISSUE_SCRIPT = new DefaultRedisScript<>(
        """
        local gen = redis.call('get', KEYS[2]) or '0'
        if gen ~= ARGV[4] then
            return 0
        end
        redis.call('hset', KEYS[1],
            'purpose', ARGV[1],
            'generation', gen,
            'expiresAtEpochMs', ARGV[2]
        )
        redis.call('pexpire', KEYS[1], tonumber(ARGV[3]))
        return 1
        """,
        Long.class
    );

    /**
     * 토큰을 소비하지 않고 용도·세대·만료 시각이 모두 유효한지 원자 확인한다.
     * KEYS: [1] pwd-verify:{userId}:token:{tokenHash}, [2] pwd-verify:{userId}:gen
     * ARGV: [1] expectedPurpose, [2] nowEpochMs
     * 반환: 1 유효, 0 무효
     */
    static final DefaultRedisScript<Long> PREVIEW_SCRIPT = new DefaultRedisScript<>(
        """
        local vals = redis.call('hmget', KEYS[1], 'purpose', 'generation', 'expiresAtEpochMs')
        if not vals[1] or vals[1] ~= ARGV[1] then
            return 0
        end
        local currentGen = redis.call('get', KEYS[2]) or '0'
        if (vals[2] or '0') ~= currentGen then
            return 0
        end
        local expiresAt = tonumber(vals[3] or '0')
        if tonumber(ARGV[2]) >= expiresAt then
            return 0
        end
        return 1
        """,
        Long.class
    );

    /**
     * 용도·세대·만료 시각이 모두 일치할 때만 토큰 키를 원자 삭제(1회 소비)한다.
     * KEYS: [1] pwd-verify:{userId}:token:{tokenHash}, [2] pwd-verify:{userId}:gen
     * ARGV: [1] expectedPurpose, [2] nowEpochMs
     * 반환: 1 소비 성공, 0 무효(미소비)
     */
    static final DefaultRedisScript<Long> CONSUME_SCRIPT = new DefaultRedisScript<>(
        """
        local vals = redis.call('hmget', KEYS[1], 'purpose', 'generation', 'expiresAtEpochMs')
        if not vals[1] or vals[1] ~= ARGV[1] then
            return 0
        end
        local currentGen = redis.call('get', KEYS[2]) or '0'
        if (vals[2] or '0') ~= currentGen then
            return 0
        end
        local expiresAt = tonumber(vals[3] or '0')
        if tonumber(ARGV[2]) >= expiresAt then
            return 0
        end
        redis.call('del', KEYS[1])
        return 1
        """,
        Long.class
    );

    private final StringRedisTemplate stringRedisTemplate;

    public String currentGeneration(long memberSn) {
        String gen = stringRedisTemplate.opsForValue().get(generationKey(memberSn));
        return (gen == null || gen.isBlank()) ? "0" : gen;
    }

    /**
     * 예상 세대와 일치할 때만 회원·용도 바인딩 1회용 비밀번호 확인 토큰을 발급한다.
     */
    public Optional<String> issueIfGenerationMatches(
        long memberSn,
        PasswordVerificationPurpose purpose,
        String expectedGeneration,
        Instant now,
        Duration ttl
    ) {
        if (purpose == null) {
            throw new IllegalArgumentException("확인 토큰 용도는 필수입니다.");
        }
        if (expectedGeneration == null || expectedGeneration.isBlank()) {
            throw new IllegalArgumentException("예상 세대는 필수입니다.");
        }
        if (now == null || ttl == null || ttl.toMillis() <= 0) {
            throw new IllegalArgumentException("확인 토큰 TTL은 0보다 커야 합니다.");
        }
        String rawToken = generateRawToken();
        String tokenHash = sha256Hex(rawToken);
        Instant expiresAt = now.plus(ttl);

        Long issued = stringRedisTemplate.execute(
            ISSUE_SCRIPT,
            List.of(tokenKey(memberSn, tokenHash), generationKey(memberSn)),
            purpose.name(),
            String.valueOf(expiresAt.toEpochMilli()),
            String.valueOf(ttl.toMillis()),
            expectedGeneration
        );
        return Long.valueOf(1L).equals(issued) ? Optional.of(rawToken) : Optional.empty();
    }

    /**
     * 입력 오류·사전 조건 불충족으로 토큰이 소진되지 않도록 소비 없이 유효성만 확인한다.
     */
    public boolean isValid(
        long memberSn,
        String rawToken,
        PasswordVerificationPurpose expectedPurpose,
        Instant now
    ) {
        if (rawToken == null || rawToken.isBlank() || expectedPurpose == null || now == null) {
            return false;
        }
        String tokenHash = sha256Hex(rawToken.strip());
        Long valid = stringRedisTemplate.execute(
            PREVIEW_SCRIPT,
            List.of(tokenKey(memberSn, tokenHash), generationKey(memberSn)),
            expectedPurpose.name(),
            String.valueOf(now.toEpochMilli())
        );
        return Long.valueOf(1L).equals(valid);
    }

    /**
     * 회원·용도·세대·만료가 일치할 때만 1회 원자 소비한다.
     */
    public boolean consume(
        long memberSn,
        String rawToken,
        PasswordVerificationPurpose expectedPurpose,
        Instant now
    ) {
        if (rawToken == null || rawToken.isBlank() || expectedPurpose == null || now == null) {
            return false;
        }
        String tokenHash = sha256Hex(rawToken.strip());
        Long consumed = stringRedisTemplate.execute(
            CONSUME_SCRIPT,
            List.of(tokenKey(memberSn, tokenHash), generationKey(memberSn)),
            expectedPurpose.name(),
            String.valueOf(now.toEpochMilli())
        );
        return Long.valueOf(1L).equals(consumed);
    }

    /**
     * 비밀번호 변경(API-USR-21)·비밀번호 재설정(API-USR-18)·회원 탈퇴(API-USR-22) 커밋 직후
     * 해당 회원의 미사용 비밀번호 확인 토큰을 모두 무효화한다.
     */
    public void revokeAllForMember(long memberSn) {
        stringRedisTemplate.opsForValue().increment(generationKey(memberSn));
    }

    static String tokenKey(long memberSn, String tokenHash) {
        return "pwd-verify:{" + memberSn + "}:token:" + tokenHash;
    }

    static String generationKey(long memberSn) {
        return "pwd-verify:{" + memberSn + "}:gen";
    }

    private static String generateRawToken() {
        byte[] bytes = new byte[TOKEN_RANDOM_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 알고리즘을 사용할 수 없습니다.", e);
        }
    }
}
