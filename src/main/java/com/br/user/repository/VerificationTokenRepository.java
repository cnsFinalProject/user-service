package com.br.user.repository;

import com.br.user.entity.IdentityVerificationPurpose;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Valkey 기반 5분 1회용 본인인증 확인 토큰(API-USR-16~18, API-USR-10) 및
 * 포트원 인증 거래 ID 재사용(Replay) 차단 저장소.
 *
 * <p>ElastiCache Serverless(Cluster Mode) 호환을 위해 모든 Lua 스크립트는
 * {@code KEYS}에 선언된 단일 키만 접근하며, 원문 토큰은 SHA-256 해시로 변환해 키에 사용한다.
 */
@Repository
@RequiredArgsConstructor
public class VerificationTokenRepository {

    private static final String TOKEN_PREFIX = "vt_";
    private static final int TOKEN_RANDOM_BYTES = 32;
    private static final String TOKEN_KEY_PREFIX = "{identity}:vtoken:";
    private static final String USED_ID_KEY_PREFIX = "{identity}:used:";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /**
     * 확인 토큰의 용도(purpose) 일치 여부를 확인하고 일치할 때만 1회 원자 소비(삭제)한다.
     * KEYS: [1] {identity}:vtoken:{tokenHash}
     * ARGV: [1] expectedPurpose
     * 반환: 소비된 페이로드 JSON (없거나 용도 불일치 시 빈 문자열)
     */
    static final DefaultRedisScript<String> CONSUME_TOKEN_SCRIPT = new DefaultRedisScript<>(
        """
        local raw = redis.call('get', KEYS[1])
        if not raw then
            return ''
        end
        local ok, decoded = pcall(cjson.decode, raw)
        if not ok or not decoded or decoded['purpose'] ~= ARGV[1] then
            return ''
        end
        redis.call('del', KEYS[1])
        return raw
        """,
        String.class
    );

    private final StringRedisTemplate stringRedisTemplate;
    private final JsonMapper jsonMapper;

    /**
     * 포트원 본인인증 거래 ID의 1회 사용을 원자적으로 선점한다 (Replay 차단).
     * 이미 사용된 ID면 {@code false}를 반환한다.
     */
    public boolean claimIdentityVerificationId(String identityVerificationId, Duration ttl) {
        if (identityVerificationId == null || identityVerificationId.isBlank()) {
            return false;
        }
        if (ttl == null || ttl.toMillis() <= 0) {
            throw new IllegalArgumentException("재사용 차단 TTL은 0보다 커야 합니다.");
        }
        return Boolean.TRUE.equals(
            stringRedisTemplate.opsForValue().setIfAbsent(
                USED_ID_KEY_PREFIX + identityVerificationId,
                "1",
                ttl
            )
        );
    }

    /**
     * 용도(purpose)·CI 해시·회원번호(선택)에 묶인 1회용 확인 토큰을 발급해 Valkey에 저장하고 원문 토큰을 반환한다.
     */
    public String issue(
        IdentityVerificationPurpose purpose,
        String ciHash,
        Long memberSn,
        Instant issuedAt,
        Duration ttl
    ) {
        if (purpose == null) {
            throw new IllegalArgumentException("확인 토큰 용도는 필수입니다.");
        }
        if (ciHash == null || ciHash.isBlank()) {
            throw new IllegalArgumentException("확인 토큰 CI 해시는 필수입니다.");
        }
        if (ttl == null || ttl.toMillis() <= 0) {
            throw new IllegalArgumentException("확인 토큰 TTL은 0보다 커야 합니다.");
        }
        String rawToken = generateRawToken();
        VerificationTokenPayload payload = new VerificationTokenPayload(
            purpose,
            ciHash,
            memberSn,
            issuedAt
        );
        stringRedisTemplate.opsForValue().set(
            TOKEN_KEY_PREFIX + hashToken(rawToken),
            jsonMapper.writeValueAsString(payload),
            ttl
        );
        return rawToken;
    }

    /**
     * 확인 토큰 페이로드를 소비하지 않고 조회한다 (입력 오류로 토큰이 소진되지 않도록 사전 검증할 때 사용).
     */
    public Optional<VerificationTokenPayload> find(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        String raw = stringRedisTemplate.opsForValue().get(TOKEN_KEY_PREFIX + hashToken(rawToken));
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(jsonMapper.readValue(raw, VerificationTokenPayload.class));
    }

    /**
     * 확인 토큰의 용도(expectedPurpose)가 일치할 때만 1회 원자 소비하고 페이로드를 반환한다.
     * 만료·미존재·용도 불일치·이미 사용됨이면 {@link Optional#empty()}를 반환한다.
     */
    public Optional<VerificationTokenPayload> consume(String rawToken, IdentityVerificationPurpose expectedPurpose) {
        if (rawToken == null || rawToken.isBlank() || expectedPurpose == null) {
            return Optional.empty();
        }
        String consumedJson = stringRedisTemplate.execute(
            CONSUME_TOKEN_SCRIPT,
            List.of(TOKEN_KEY_PREFIX + hashToken(rawToken)),
            expectedPurpose.name()
        );
        if (consumedJson == null || consumedJson.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(jsonMapper.readValue(consumedJson, VerificationTokenPayload.class));
    }

    private static String generateRawToken() {
        byte[] bytes = new byte[TOKEN_RANDOM_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String hashToken(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(rawToken.strip().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 알고리즘을 사용할 수 없습니다.", e);
        }
    }

    public record VerificationTokenPayload(
        IdentityVerificationPurpose purpose,
        String ciHash,
        Long memberSn,
        Instant issuedAt
    ) {
        @Override
        public String toString() {
            return "VerificationTokenPayload[purpose=" + purpose
                + ", memberSn=" + memberSn
                + ", issuedAt=" + issuedAt + "]";
        }
    }
}
