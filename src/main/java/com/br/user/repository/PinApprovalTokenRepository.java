package com.br.user.repository;

import com.br.user.dto.PinApprovalPurpose;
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
 * Valkey 기반 PIN 1회용 승인 토큰(API-USR-09 · INT-USR-03) 저장소.
 *
 * <p>ElastiCache Serverless(Cluster Mode) 다중 키 Lua 호환과 슬롯 분산을 위해
 * 모든 키에 회원별 해시 태그({@code pin-approval:{userId}:...})를 적용한다.
 * 토큰 원문과 작업 식별자(operationId)는 SHA-256 해시로 키를 구성한다.
 */
@Repository
@RequiredArgsConstructor
public class PinApprovalTokenRepository {

    private static final String TOKEN_PREFIX = "pat_";
    private static final int TOKEN_RANDOM_BYTES = 32;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /**
     * 현재 회원 승인 세대(generation)가 예상 세대와 일치할 때만 새 승인 토큰 Hash를 원자 저장한다.
     * PIN 검증 중 PIN 변경으로 세대가 증가한 경우 발급을 거절(0)해 구 PIN 토큰 발급 경합을 차단한다.
     * KEYS: [1] pin-approval:{userId}:token:{tokenHash}, [2] pin-approval:{userId}:gen
     * ARGV: [1] purpose, [2] targetId(빈 문자열 허용), [3] expiresAtEpochMs, [4] ttlMs, [5] expectedGen
     */
    static final DefaultRedisScript<Long> ISSUE_APPROVAL_SCRIPT = new DefaultRedisScript<>(
        """
        local gen = redis.call('get', KEYS[2]) or '0'
        if gen ~= ARGV[5] then
            return 0
        end
        redis.call('hset', KEYS[1],
            'purpose', ARGV[1],
            'targetId', ARGV[2],
            'generation', gen,
            'status', 'ACTIVE',
            'expiresAtEpochMs', ARGV[3]
        )
        redis.call('pexpire', KEYS[1], tonumber(ARGV[4]))
        return 1
        """,
        Long.class
    );

    /**
     * 작업 단위 멱등성 확인 → 바인딩/상태/세대/만료 검증 → ACTIVE→CONSUMED 원자 전이.
     *
     * KEYS:
     *   [1] pin-approval:{userId}:token:{tokenHash}
     *   [2] pin-approval:{userId}:gen
     *   [3] pin-approval:{userId}:op:{opIdHash}
     * ARGV:
     *   [1] tokenHash
     *   [2] expectedPurpose
     *   [3] expectedTargetId (빈 문자열이면 null)
     *   [4] nowEpochMs
     *   [5] idempotencyTtlMs
     *
     * 반환: { "VALID" | "INVALID", reason }
     */
    @SuppressWarnings("rawtypes")
    static final DefaultRedisScript<List> CONSUME_APPROVAL_SCRIPT = new DefaultRedisScript<>(
        """
        local opVals = redis.call('hmget', KEYS[3], 'tokenHash', 'purpose', 'targetId', 'valid', 'reason')
        if opVals[4] then
            if opVals[1] == ARGV[1] and (opVals[2] or '') == ARGV[2] and (opVals[3] or '') == ARGV[3] then
                if opVals[4] == 'true' then
                    return {'VALID', ''}
                end
                return {'INVALID', opVals[5] or 'OPERATION_FAILED'}
            end
            return {'INVALID', 'OPERATION_CONFLICT'}
        end

        local tok = redis.call('hmget', KEYS[1], 'purpose', 'targetId', 'generation', 'status', 'expiresAtEpochMs')
        if not tok[4] then
            return {'INVALID', 'TOKEN_NOT_FOUND'}
        end

        if (tok[1] or '') ~= ARGV[2] or (tok[2] or '') ~= ARGV[3] then
            return {'INVALID', 'BINDING_MISMATCH'}
        end

        if tok[4] == 'CONSUMED' then
            return {'INVALID', 'ALREADY_USED'}
        end

        local currentGen = redis.call('get', KEYS[2]) or '0'
        if (tok[3] or '0') ~= currentGen then
            return {'INVALID', 'TOKEN_REVOKED'}
        end

        local expiresAt = tonumber(tok[5] or '0')
        local nowMs = tonumber(ARGV[4])
        if nowMs >= expiresAt then
            return {'INVALID', 'TOKEN_EXPIRED'}
        end

        local idemTtl = tonumber(ARGV[5])
        redis.call('hset', KEYS[1], 'status', 'CONSUMED')
        redis.call('pexpire', KEYS[1], idemTtl)
        redis.call('hset', KEYS[3],
            'tokenHash', ARGV[1],
            'purpose', ARGV[2],
            'targetId', ARGV[3],
            'valid', 'true',
            'reason', ''
        )
        redis.call('pexpire', KEYS[3], idemTtl)
        return {'VALID', ''}
        """,
        List.class
    );

    /**
     * API-USR-23(PIN 변경) 사전 확인: 소비 없이 CHANGE_PIN · targetId='' · ACTIVE · 세대 일치 · 미만료 여부를 확인한다.
     * KEYS: [1] pin-approval:{userId}:token:{tokenHash}, [2] pin-approval:{userId}:gen
     * ARGV: [1] nowEpochMs
     * 반환: 1 유효, 0 무효
     */
    static final DefaultRedisScript<Long> PREVIEW_CHANGE_PIN_SCRIPT = new DefaultRedisScript<>(
        """
        local tok = redis.call('hmget', KEYS[1], 'purpose', 'targetId', 'generation', 'status', 'expiresAtEpochMs')
        if tok[4] ~= 'ACTIVE' then
            return 0
        end
        if (tok[1] or '') ~= 'CHANGE_PIN' or (tok[2] or '') ~= '' then
            return 0
        end
        local currentGen = redis.call('get', KEYS[2]) or '0'
        if (tok[3] or '0') ~= currentGen then
            return 0
        end
        if tonumber(ARGV[1]) >= tonumber(tok[5] or '0') then
            return 0
        end
        return 1
        """,
        Long.class
    );

    /**
     * API-USR-23(PIN 변경) 엄격한 1회 원자 소비: operationId 멱등성 우회 없이 ACTIVE 상태만 CONSUMED로 전환한다.
     * KEYS: [1] pin-approval:{userId}:token:{tokenHash}, [2] pin-approval:{userId}:gen
     * ARGV: [1] nowEpochMs
     * 반환: 1 소비 성공, 0 무효(미소비)
     */
    static final DefaultRedisScript<Long> CONSUME_CHANGE_PIN_SCRIPT = new DefaultRedisScript<>(
        """
        local tok = redis.call('hmget', KEYS[1], 'purpose', 'targetId', 'generation', 'status', 'expiresAtEpochMs')
        if tok[4] ~= 'ACTIVE' then
            return 0
        end
        if (tok[1] or '') ~= 'CHANGE_PIN' or (tok[2] or '') ~= '' then
            return 0
        end
        local currentGen = redis.call('get', KEYS[2]) or '0'
        if (tok[3] or '0') ~= currentGen then
            return 0
        end
        if tonumber(ARGV[1]) >= tonumber(tok[5] or '0') then
            return 0
        end
        redis.call('hset', KEYS[1], 'status', 'CONSUMED')
        return 1
        """,
        Long.class
    );

    private final StringRedisTemplate stringRedisTemplate;

    /**
     * 회원의 현재 승인 토큰 세대(generation)를 조회한다 (키가 없으면 "0").
     */
    public String currentGeneration(long memberSn) {
        String gen = stringRedisTemplate.opsForValue().get(generationKey(memberSn));
        return (gen == null || gen.isBlank()) ? "0" : gen;
    }

    /**
     * 회원·용도·대상에 바인딩된 1회용 PIN 승인 토큰을 예상 세대 일치 시에만 원자 발급한다.
     *
     * @return 발급 성공 시 원문 토큰, 검증 중 PIN 변경으로 세대가 달라졌으면 {@link Optional#empty()}
     */
    public Optional<String> issueIfGenerationMatches(
        long memberSn,
        PinApprovalPurpose purpose,
        Long targetId,
        String expectedGeneration,
        Instant now,
        Duration ttl
    ) {
        if (purpose == null) {
            throw new IllegalArgumentException("승인 용도는 필수입니다.");
        }
        if (expectedGeneration == null || expectedGeneration.isBlank()) {
            throw new IllegalArgumentException("예상 승인 세대는 필수입니다.");
        }
        if (now == null || ttl == null || ttl.toMillis() <= 0) {
            throw new IllegalArgumentException("승인 토큰 TTL은 0보다 커야 합니다.");
        }
        String rawToken = generateRawToken();
        String tokenHash = sha256Hex(rawToken);
        Instant expiresAt = now.plus(ttl);

        Long issued = stringRedisTemplate.execute(
            ISSUE_APPROVAL_SCRIPT,
            List.of(tokenKey(memberSn, tokenHash), generationKey(memberSn)),
            purpose.name(),
            normalizeTargetId(targetId),
            String.valueOf(expiresAt.toEpochMilli()),
            String.valueOf(ttl.toMillis()),
            expectedGeneration
        );
        return Long.valueOf(1L).equals(issued) ? Optional.of(rawToken) : Optional.empty();
    }

    /**
     * 승인 토큰을 1회 원자 소비하며, 동일 {@code operationId} 재시도 시 최초 결과를 그대로 반환한다.
     */
    public ConsumeResult consume(
        long memberSn,
        String rawToken,
        PinApprovalPurpose expectedPurpose,
        Long expectedTargetId,
        String operationId,
        Instant now,
        Duration idempotencyTtl
    ) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new IllegalArgumentException("승인 토큰은 비어 있을 수 없습니다.");
        }
        if (expectedPurpose == null) {
            throw new IllegalArgumentException("예상 승인 용도는 필수입니다.");
        }
        if (operationId == null || operationId.isBlank()) {
            throw new IllegalArgumentException("작업 식별자(operationId)는 비어 있을 수 없습니다.");
        }
        if (now == null || idempotencyTtl == null || idempotencyTtl.toMillis() <= 0) {
            throw new IllegalArgumentException("멱등 보존 TTL은 0보다 커야 합니다.");
        }
        String tokenHash = sha256Hex(rawToken.strip());
        String opHash = sha256Hex(operationId.strip());

        List<?> result = stringRedisTemplate.execute(
            CONSUME_APPROVAL_SCRIPT,
            List.of(tokenKey(memberSn, tokenHash), generationKey(memberSn), operationKey(memberSn, opHash)),
            tokenHash,
            expectedPurpose.name(),
            normalizeTargetId(expectedTargetId),
            String.valueOf(now.toEpochMilli()),
            String.valueOf(idempotencyTtl.toMillis())
        );
        if (result == null || result.isEmpty()) {
            throw new IllegalStateException("PIN 승인 토큰 소비 Lua 스크립트가 비정상 빈 결과를 반환했습니다.");
        }
        boolean valid = "VALID".equals(String.valueOf(result.get(0)));
        String reason = result.size() > 1 && result.get(1) != null ? String.valueOf(result.get(1)) : "";
        return valid ? new ConsumeResult(true, null) : new ConsumeResult(false, reason.isBlank() ? "INVALID" : reason);
    }

    /**
     * API-USR-23 PIN 변경 전, 입력 오류로 토큰이 소진되지 않도록 소비 없이 CHANGE_PIN 승인 토큰 유효성만 확인한다.
     */
    public boolean isChangePinTokenValid(long memberSn, String rawToken, Instant now) {
        if (rawToken == null || rawToken.isBlank() || now == null) {
            return false;
        }
        String tokenHash = sha256Hex(rawToken.strip());
        Long valid = stringRedisTemplate.execute(
            PREVIEW_CHANGE_PIN_SCRIPT,
            List.of(tokenKey(memberSn, tokenHash), generationKey(memberSn)),
            String.valueOf(now.toEpochMilli())
        );
        return Long.valueOf(1L).equals(valid);
    }

    /**
     * API-USR-23 PIN 변경 전용 엄격한 1회 원자 소비 (operationId 멱등성 재사용 없음).
     */
    public boolean consumeChangePinToken(long memberSn, String rawToken, Instant now) {
        if (rawToken == null || rawToken.isBlank() || now == null) {
            return false;
        }
        String tokenHash = sha256Hex(rawToken.strip());
        Long consumed = stringRedisTemplate.execute(
            CONSUME_CHANGE_PIN_SCRIPT,
            List.of(tokenKey(memberSn, tokenHash), generationKey(memberSn)),
            String.valueOf(now.toEpochMilli())
        );
        return Long.valueOf(1L).equals(consumed);
    }

    /**
     * PIN 변경(API-USR-23) · PIN 재설정(API-USR-10) 시 해당 회원의 미사용 승인 토큰을 일괄 무효화한다.
     *
     * <p>호출 순서 불변식: 반드시 MariaDB {@code pin_hash} 변경 트랜잭션이 커밋된 뒤에 호출해야 한다.
     * DB 커밋 전에 세대를 먼저 증가시키면, 진행 중인 구 PIN 검증 요청이 새 세대를 선조회해
     * 구 PIN으로 새 세대 토큰을 발급하는 경합이 열릴 수 있다.
     */
    public void revokeAllForMember(long memberSn) {
        stringRedisTemplate.opsForValue().increment(generationKey(memberSn));
    }

    static String tokenKey(long memberSn, String tokenHash) {
        return "pin-approval:{" + memberSn + "}:token:" + tokenHash;
    }

    static String generationKey(long memberSn) {
        return "pin-approval:{" + memberSn + "}:gen";
    }

    static String operationKey(long memberSn, String opHash) {
        return "pin-approval:{" + memberSn + "}:op:" + opHash;
    }

    private static String normalizeTargetId(Long targetId) {
        return targetId == null ? "" : String.valueOf(targetId);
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

    public record ConsumeResult(boolean valid, String reason) {
    }
}
