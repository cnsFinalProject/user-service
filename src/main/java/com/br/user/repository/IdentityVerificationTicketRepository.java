package com.br.user.repository;

import com.br.user.entity.IdentityVerificationPurpose;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Valkey 기반 공용 본인인증 ID 티켓 저장소 (모바일 포트원 1단계 발급 · 목적 바인딩 · 1회 소비).
 *
 * <p>회원가입(SIGNUP)은 가입 예약 키({@code {signup}:req:{signupId}})와 동일 해시 태그({@code {signup}})의
 * 단일 활성 키({@code {signup}:identity:active:{signupId}})에 티켓 JSON을 직접 저장한다.
 * Lua 스크립트가 {@code KEYS}에 선언된 키만 접근하므로 ElastiCache Serverless(Cluster Mode)에서도 안전하다.
 * 그 외 용도(FIND_LOGIN_ID, RESET_PASSWORD, RESET_PIN 등)는 {@code {identity}:ticket:{id}} 키를 사용한다.
 */
@Repository
@RequiredArgsConstructor
public class IdentityVerificationTicketRepository {

    private static final String SIGNUP_REQ_KEY_PREFIX = "{signup}:req:";
    private static final String SIGNUP_ACTIVE_KEY_PREFIX = "{signup}:identity:active:";
    private static final String SIGNUP_LOCK_KEY_PREFIX = "{signup}:identity:lock:";
    private static final String GENERAL_TICKET_KEY_PREFIX = "{identity}:ticket:";

    /**
     * 가입용 본인인증 티켓 원자 발급 스크립트 (동적 키 접근 없음).
     * KEYS: [1] {signup}:req:{signupId}, [2] {signup}:identity:active:{signupId}
     * ARGV: [1] newTicketJson, [2] maxTtlMillis
     *
     * 반환:
     * - "" (빈 문자열): 가입 예약이 존재하지 않거나 만료됨
     * - 기존 활성 티켓 JSON: 이미 유효한 활성 티켓이 있어 그대로 멱등 반환 (TTL 연장 안 함)
     * - newTicketJson: min(예약 잔여 PTTL, maxTtlMillis)로 신규 티켓을 원자 저장 후 반환
     */
    static final DefaultRedisScript<String> ISSUE_SIGNUP_TICKET_SCRIPT = new DefaultRedisScript<>(
        """
        local reqPttl = redis.call('pttl', KEYS[1])
        if reqPttl <= 0 then
            return ''
        end
        local existing = redis.call('get', KEYS[2])
        if existing then
            return existing
        end
        local maxTtl = tonumber(ARGV[2])
        local ttl = reqPttl
        if maxTtl < ttl then
            ttl = maxTtl
        end
        redis.call('set', KEYS[2], ARGV[1], 'PX', ttl)
        return ARGV[1]
        """,
        String.class
    );

    /**
     * 가입용 본인인증 티켓 1회 원자 소비 스크립트 (API-USR-05 DB 커밋·세션 저장 후 호출).
     * KEYS: [1] {signup}:identity:active:{signupId}
     * ARGV: [1] expectedTicketId
     */
    static final DefaultRedisScript<Long> CONSUME_SIGNUP_TICKET_SCRIPT = new DefaultRedisScript<>(
        """
        local raw = redis.call('get', KEYS[1])
        if not raw then
            return 0
        end
        local ok, decoded = pcall(cjson.decode, raw)
        if ok and decoded and decoded['identityVerificationId'] == ARGV[1] then
            return redis.call('del', KEYS[1])
        end
        return 0
        """,
        Long.class
    );

    /**
     * 포트원 조회 직후 가입 예약·티켓 유효성을 재확인하면서 완료 처리 권한(락)을 원자적으로 확보한다.
     * KEYS: [1] {signup}:req:{signupId}, [2] {signup}:identity:active:{signupId}, [3] {signup}:identity:lock:{signupId}
     * ARGV: [1] expectedTicketId, [2] lockToken, [3] lockTtlMillis
     */
    static final DefaultRedisScript<String> ACQUIRE_SIGNUP_COMPLETION_LOCK_SCRIPT = new DefaultRedisScript<>(
        """
        if redis.call('pttl', KEYS[1]) <= 0 then
            return 'EXPIRED'
        end
        local raw = redis.call('get', KEYS[2])
        if not raw then
            return 'TICKET_INVALID'
        end
        local ok, decoded = pcall(cjson.decode, raw)
        if not ok or not decoded or decoded['identityVerificationId'] ~= ARGV[1] then
            return 'TICKET_INVALID'
        end
        if redis.call('set', KEYS[3], ARGV[2], 'NX', 'PX', tonumber(ARGV[3])) then
            return 'ACQUIRED'
        end
        return 'LOCKED'
        """,
        String.class
    );

    /**
     * 완료 처리 락 소유자 토큰이 일치할 때만 안전하게 해제한다.
     * KEYS: [1] {signup}:identity:lock:{signupId}
     * ARGV: [1] lockToken
     */
    static final DefaultRedisScript<Long> RELEASE_SIGNUP_COMPLETION_LOCK_SCRIPT = new DefaultRedisScript<>(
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

    /**
     * 가입 요청(signupId)에 묶인 본인인증 ID를 원자적으로 발급하거나, 이미 유효한 활성 티켓이 있으면 멱등 반환한다.
     * 가입 예약이 없거나 만료되었으면 {@link Optional#empty()}를 반환한다.
     */
    public Optional<String> issueSignupTicket(
        String signupId,
        String newTicketId,
        Instant issuedAt,
        Duration maxTtl
    ) {
        if (maxTtl == null || maxTtl.toMillis() <= 0) {
            throw new IllegalArgumentException("본인인증 티켓 TTL은 0보다 커야 합니다.");
        }
        IdentityVerificationTicket candidate = new IdentityVerificationTicket(
            newTicketId,
            IdentityVerificationPurpose.SIGNUP,
            signupId,
            issuedAt
        );
        String candidateJson = jsonMapper.writeValueAsString(candidate);

        String storedJson = stringRedisTemplate.execute(
            ISSUE_SIGNUP_TICKET_SCRIPT,
            List.of(
                SIGNUP_REQ_KEY_PREFIX + signupId,
                SIGNUP_ACTIVE_KEY_PREFIX + signupId
            ),
            candidateJson,
            String.valueOf(maxTtl.toMillis())
        );
        if (storedJson == null || storedJson.isBlank()) {
            return Optional.empty();
        }
        IdentityVerificationTicket stored = jsonMapper.readValue(storedJson, IdentityVerificationTicket.class);
        return Optional.of(stored.identityVerificationId());
    }

    /**
     * 일반 목적(FIND_LOGIN_ID, RESET_PASSWORD, RESET_PIN 등)의 본인인증 ID 티켓을 발급한다.
     */
    public IdentityVerificationTicket issueGeneralTicket(
        String ticketId,
        IdentityVerificationPurpose purpose,
        String ownerId,
        Instant issuedAt,
        Duration ttl
    ) {
        if (purpose == null || purpose == IdentityVerificationPurpose.SIGNUP) {
            throw new IllegalArgumentException("일반 티켓 발급에는 SIGNUP 외의 목적이 필요합니다.");
        }
        if (ttl == null || ttl.toMillis() <= 0) {
            throw new IllegalArgumentException("본인인증 티켓 TTL은 0보다 커야 합니다.");
        }
        IdentityVerificationTicket ticket = new IdentityVerificationTicket(
            ticketId,
            purpose,
            ownerId,
            issuedAt
        );
        stringRedisTemplate.opsForValue().set(
            GENERAL_TICKET_KEY_PREFIX + ticketId,
            jsonMapper.writeValueAsString(ticket),
            ttl
        );
        return ticket;
    }

    /**
     * 가입 요청(signupId)의 활성 본인인증 티켓을 조회한다 (API-USR-05 포트원 조회 전 ID·목적·소유자 대조용).
     */
    public Optional<IdentityVerificationTicket> findSignupTicket(String signupId) {
        String raw = stringRedisTemplate.opsForValue().get(SIGNUP_ACTIVE_KEY_PREFIX + signupId);
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(jsonMapper.readValue(raw, IdentityVerificationTicket.class));
    }

    /**
     * 일반 목적 본인인증 티켓을 조회한다 (포트원 조회 전 목적·소유자 대조용, 소비하지 않음 — P2 503 재조회 보장).
     */
    public Optional<IdentityVerificationTicket> findGeneralTicket(String ticketId) {
        String raw = stringRedisTemplate.opsForValue().get(GENERAL_TICKET_KEY_PREFIX + ticketId);
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(jsonMapper.readValue(raw, IdentityVerificationTicket.class));
    }

    /**
     * 가입용 본인인증 티켓을 기대 ID가 일치할 때만 1회 원자 소비(삭제)한다.
     */
    public boolean consumeSignupTicket(String signupId, String expectedTicketId) {
        Long deleted = stringRedisTemplate.execute(
            CONSUME_SIGNUP_TICKET_SCRIPT,
            List.of(SIGNUP_ACTIVE_KEY_PREFIX + signupId),
            expectedTicketId
        );
        return Long.valueOf(1L).equals(deleted);
    }

    /**
     * 포트원 조회 직후 가입 예약·티켓이 여전히 유효한지 확인하고 완료 처리 락을 원자적으로 확보한다.
     */
    public SignupCompletionLockResult acquireSignupCompletionLock(
        String signupId,
        String expectedTicketId,
        String lockToken,
        Duration lockTtl
    ) {
        if (lockTtl == null || lockTtl.toMillis() <= 0) {
            throw new IllegalArgumentException("완료 처리 락 TTL은 0보다 커야 합니다.");
        }
        String result = stringRedisTemplate.execute(
            ACQUIRE_SIGNUP_COMPLETION_LOCK_SCRIPT,
            List.of(
                SIGNUP_REQ_KEY_PREFIX + signupId,
                SIGNUP_ACTIVE_KEY_PREFIX + signupId,
                SIGNUP_LOCK_KEY_PREFIX + signupId
            ),
            expectedTicketId,
            lockToken,
            String.valueOf(lockTtl.toMillis())
        );
        if ("ACQUIRED".equals(result)) {
            return SignupCompletionLockResult.ACQUIRED;
        }
        if ("EXPIRED".equals(result)) {
            return SignupCompletionLockResult.EXPIRED;
        }
        if ("TICKET_INVALID".equals(result)) {
            return SignupCompletionLockResult.TICKET_INVALID;
        }
        return SignupCompletionLockResult.LOCKED;
    }

    /**
     * 가입 완료 응답 유실 복구 경로에서 동시 재시도를 직렬화하기 위해 완료 락 키를 원자적으로 획득한다.
     */
    public boolean acquireSignupRecoveryLock(String signupId, String lockToken, Duration lockTtl) {
        if (lockTtl == null || lockTtl.toMillis() <= 0) {
            throw new IllegalArgumentException("완료 처리 락 TTL은 0보다 커야 합니다.");
        }
        return Boolean.TRUE.equals(
            stringRedisTemplate.opsForValue().setIfAbsent(SIGNUP_LOCK_KEY_PREFIX + signupId, lockToken, lockTtl)
        );
    }

    /**
     * 최종 세션 저장 직전에 현재 요청이 여전히 완료 처리 락의 소유자인지 확인한다.
     */
    public boolean isSignupCompletionLockHeldBy(String signupId, String lockToken) {
        if (lockToken == null) {
            return false;
        }
        return lockToken.equals(stringRedisTemplate.opsForValue().get(SIGNUP_LOCK_KEY_PREFIX + signupId));
    }

    /**
     * 완료 처리 락을 소유 토큰이 일치할 때만 해제한다.
     */
    public void releaseSignupCompletionLock(String signupId, String lockToken) {
        stringRedisTemplate.execute(
            RELEASE_SIGNUP_COMPLETION_LOCK_SCRIPT,
            List.of(SIGNUP_LOCK_KEY_PREFIX + signupId),
            lockToken
        );
    }

    /**
     * 일반 목적 본인인증 티켓을 1회 소비(삭제)한다.
     */
    public boolean consumeGeneralTicket(String ticketId) {
        return Boolean.TRUE.equals(stringRedisTemplate.delete(GENERAL_TICKET_KEY_PREFIX + ticketId));
    }

    public enum SignupCompletionLockResult {
        ACQUIRED,
        EXPIRED,
        TICKET_INVALID,
        LOCKED
    }
}
