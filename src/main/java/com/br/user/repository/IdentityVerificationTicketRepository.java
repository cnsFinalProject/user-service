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
 * <p>회원가입(SIGNUP)은 가입 예약 키({@code {signup}:req:{signupId}})와 동일 해시 태그({@code {signup}})를 사용해
 * ElastiCache Serverless(Cluster Mode)에서도 예약 잔여 TTL 확인과 활성 티켓 멱등 발급을 단일 Lua로 원자 처리한다.
 * 그 외 용도(FIND_LOGIN_ID, RESET_PASSWORD, RESET_PIN 등)는 {@code {identity}:ticket:{id}} 키를 사용한다.
 */
@Repository
@RequiredArgsConstructor
public class IdentityVerificationTicketRepository {

    private static final String SIGNUP_REQ_KEY_PREFIX = "{signup}:req:";
    private static final String SIGNUP_ACTIVE_KEY_PREFIX = "{signup}:identity:active:";
    private static final String SIGNUP_TICKET_KEY_PREFIX = "{signup}:identity:ticket:";
    private static final String GENERAL_TICKET_KEY_PREFIX = "{identity}:ticket:";

    /**
     * 가입용 본인인증 티켓 원자 발급 스크립트.
     * KEYS: [1] {signup}:req:{signupId}, [2] {signup}:identity:active:{signupId}, [3] {signup}:identity:ticket:{newId}
     * ARGV: [1] newId, [2] ticketJson, [3] maxTtlMillis, [4] signupTicketPrefix
     *
     * 반환:
     * - "" (빈 문자열): 가입 예약이 존재하지 않거나 만료됨
     * - 기존 활성 ID: 이미 유효한 활성 티켓이 있어 그대로 멱등 반환 (TTL 연장 안 함)
     * - newId: min(예약 잔여 PTTL, maxTtlMillis)로 신규 티켓과 활성 포인터를 원자 저장
     */
    static final DefaultRedisScript<String> ISSUE_SIGNUP_TICKET_SCRIPT = new DefaultRedisScript<>(
        """
        local reqPttl = redis.call('pttl', KEYS[1])
        if reqPttl <= 0 then
            return ''
        end
        local existingId = redis.call('get', KEYS[2])
        if existingId then
            local existingKey = ARGV[4] .. existingId
            if redis.call('exists', existingKey) == 1 then
                return existingId
            end
        end
        local maxTtl = tonumber(ARGV[3])
        local ttl = reqPttl
        if maxTtl < ttl then
            ttl = maxTtl
        end
        redis.call('set', KEYS[3], ARGV[2], 'PX', ttl)
        redis.call('set', KEYS[2], ARGV[1], 'PX', ttl)
        return ARGV[1]
        """,
        String.class
    );

    /**
     * 가입용 본인인증 티켓 1회 원자 소비 스크립트 (API-USR-05 DB 커밋 후 호출).
     * KEYS: [1] {signup}:identity:ticket:{id}, [2] {signup}:identity:active:{signupId}
     * ARGV: [1] id
     */
    static final DefaultRedisScript<Long> CONSUME_SIGNUP_TICKET_SCRIPT = new DefaultRedisScript<>(
        """
        local deleted = redis.call('del', KEYS[1])
        local activeId = redis.call('get', KEYS[2])
        if activeId == ARGV[1] then
            redis.call('del', KEYS[2])
        end
        return deleted
        """,
        Long.class
    );

    private final StringRedisTemplate stringRedisTemplate;
    private final JsonMapper jsonMapper;

    /**
     * 가입 요청(signupId)에 묶인 본인인증 ID를 원자적으로 발급하거나, 이미 유효한 활성 ID가 있으면 멱등 반환한다.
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
        IdentityVerificationTicket ticket = new IdentityVerificationTicket(
            newTicketId,
            IdentityVerificationPurpose.SIGNUP,
            signupId,
            issuedAt,
            issuedAt.plus(maxTtl)
        );
        String ticketJson = jsonMapper.writeValueAsString(ticket);

        String issuedId = stringRedisTemplate.execute(
            ISSUE_SIGNUP_TICKET_SCRIPT,
            List.of(
                SIGNUP_REQ_KEY_PREFIX + signupId,
                SIGNUP_ACTIVE_KEY_PREFIX + signupId,
                SIGNUP_TICKET_KEY_PREFIX + newTicketId
            ),
            newTicketId,
            ticketJson,
            String.valueOf(maxTtl.toMillis()),
            SIGNUP_TICKET_KEY_PREFIX
        );
        if (issuedId == null || issuedId.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(issuedId);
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
            issuedAt,
            issuedAt.plus(ttl)
        );
        stringRedisTemplate.opsForValue().set(
            GENERAL_TICKET_KEY_PREFIX + ticketId,
            jsonMapper.writeValueAsString(ticket),
            ttl
        );
        return ticket;
    }

    /**
     * 본인인증 티켓을 조회한다 (포트원 조회 전 목적·소유자 검증용, 아직 소비하지 않음 — P2 503 재조회 보장).
     */
    public Optional<IdentityVerificationTicket> findTicket(
        String ticketId,
        IdentityVerificationPurpose purpose
    ) {
        String key = (purpose == IdentityVerificationPurpose.SIGNUP
            ? SIGNUP_TICKET_KEY_PREFIX
            : GENERAL_TICKET_KEY_PREFIX) + ticketId;
        String raw = stringRedisTemplate.opsForValue().get(key);
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(jsonMapper.readValue(raw, IdentityVerificationTicket.class));
    }

    /**
     * 검증 및 DB 반영이 완료된 본인인증 티켓을 1회 소비(삭제)한다.
     */
    public boolean consumeTicket(
        String ticketId,
        IdentityVerificationPurpose purpose,
        String ownerId
    ) {
        if (purpose == IdentityVerificationPurpose.SIGNUP) {
            Long deleted = stringRedisTemplate.execute(
                CONSUME_SIGNUP_TICKET_SCRIPT,
                List.of(SIGNUP_TICKET_KEY_PREFIX + ticketId, SIGNUP_ACTIVE_KEY_PREFIX + ownerId),
                ticketId
            );
            return Long.valueOf(1L).equals(deleted);
        }
        return Boolean.TRUE.equals(stringRedisTemplate.delete(GENERAL_TICKET_KEY_PREFIX + ticketId));
    }
}
