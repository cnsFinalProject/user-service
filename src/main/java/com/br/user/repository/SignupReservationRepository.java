package com.br.user.repository;

import com.br.user.entity.TermsCode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Valkey 기반 회원가입 30분 임시 예약 저장소.
 * API-USR-02(회원가입 시작)에서 아이디 점유와 가입 요청 상세를 단일 Lua 스크립트로 원자 저장하고,
 * API-USR-04(약관 동의)는 별도 키({@code {signup}:terms:{signupId}})에 단일 Lua로 원자 기록해
 * 예약 상세({@code refreshTokenHash} 등)와의 갱신 경합 및 동시 호출 덮어쓰기를 방지한다.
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

    /** 약관 동의 기록 JSON 키: {signup}:terms:{signupId} -> JSON({agreedAt, agreedTerms}) */
    private static final String TERMS_KEY_PREFIX = "{signup}:terms:";

    /**
     * 가입 완료 응답 유실 복구용 단기 키: {signup}:completed:{signupId} -> JSON({identityVerificationId, memberSn, resumeLoginId}).
     * 개인정보 원문과 토큰 평문은 저장하지 않는다.
     */
    private static final String COMPLETED_KEY_PREFIX = "{signup}:completed:";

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

    /**
     * 가입 예약 존재·잔여 TTL 확인과 약관 동의 최초 기록을 단일 원자 연산으로 수행하는 Lua 스크립트.
     * KEYS: [1] {signup}:req:{signupId}, [2] {signup}:terms:{signupId}
     * ARGV: [1] newTermsJson
     *
     * 반환:
     * - "" (빈 문자열): 가입 예약이 존재하지 않거나 만료됨
     * - 기존 동의 JSON: 이미 동의가 기록되어 있어 최초 agreedAt을 그대로 멱등 반환
     * - newTermsJson: 예약 잔여 PTTL로 최초 동의 기록 저장 후 반환 (TTL 연장 안 함)
     */
    static final DefaultRedisScript<String> RECORD_TERMS_AGREEMENT_SCRIPT = new DefaultRedisScript<>(
        """
        local pttl = redis.call('pttl', KEYS[1])
        if pttl <= 0 then
            return ''
        end
        local existing = redis.call('get', KEYS[2])
        if existing then
            return existing
        end
        redis.call('set', KEYS[2], ARGV[1], 'PX', pttl)
        return ARGV[1]
        """,
        String.class
    );

    /**
     * 가입 예약 상세({signup}:req:{signupId})·약관 동의({signup}:terms:{signupId})를 삭제하고,
     * 아이디 점유 키({signup}:login-id:{loginId})는 소유자(signupId)가 일치할 때만 삭제하는 단일 Lua 스크립트.
     * KEYS: [1] {signup}:req:{signupId}, [2] {signup}:terms:{signupId}, [3] {signup}:login-id:{loginId}
     * ARGV: [1] signupId
     */
    static final DefaultRedisScript<Long> RELEASE_SIGNUP_SCRIPT = new DefaultRedisScript<>(
        """
        redis.call('del', KEYS[1], KEYS[2])
        if redis.call('get', KEYS[3]) == ARGV[1] then
            redis.call('del', KEYS[3])
        end
        return 1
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

    /**
     * API-USR-04 약관 동의 시각과 동의 약관 버전을 별도 키({@code {signup}:terms:{signupId}})에 단일 Lua로 원자 기록한다.
     * - 예약이 없거나 만료되었으면 {@link Optional#empty()}를 반환한다.
     * - 동시 호출 또는 재호출 시 최초 기록된 {@code agreedAt}을 그대로 반환한다(원자적 PUT 멱등성).
     * - 예약 상세 키({@code refreshTokenHash} 등)를 수정하지 않으며 잔여 TTL도 연장하지 않는다.
     */
    public Optional<Instant> recordTermsAgreement(
        String signupId,
        Map<TermsCode, String> agreedTerms,
        Instant now
    ) {
        String candidateJson = jsonMapper.writeValueAsString(
            new TermsAgreementPayload(now.toString(), agreedTerms)
        );

        String storedJson = stringRedisTemplate.execute(
            RECORD_TERMS_AGREEMENT_SCRIPT,
            List.of(REQUEST_KEY_PREFIX + signupId, TERMS_KEY_PREFIX + signupId),
            candidateJson
        );
        if (storedJson == null || storedJson.isBlank()) {
            return Optional.empty();
        }
        TermsAgreementPayload stored = jsonMapper.readValue(storedJson, TermsAgreementPayload.class);
        return Optional.of(Instant.parse(stored.agreedAt()));
    }

    /** 가입 요청 상세({signup}:req:{signupId})를 조회한다. 만료·미존재 시 Optional.empty(). */
    public Optional<SignupReservation> findReservation(String signupId) {
        String raw = stringRedisTemplate.opsForValue().get(REQUEST_KEY_PREFIX + signupId);
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        SignupReservationPayload payload = jsonMapper.readValue(raw, SignupReservationPayload.class);
        return Optional.of(new SignupReservation(
            payload.loginId(),
            payload.passwordHash(),
            payload.refreshTokenHash(),
            Instant.parse(payload.expiresAt())
        ));
    }

    /** 약관 동의 기록({signup}:terms:{signupId})을 조회한다. 미동의·만료 시 Optional.empty(). */
    public Optional<AgreedTermsRecord> findTermsAgreement(String signupId) {
        String raw = stringRedisTemplate.opsForValue().get(TERMS_KEY_PREFIX + signupId);
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        TermsAgreementPayload payload = jsonMapper.readValue(raw, TermsAgreementPayload.class);
        return Optional.of(new AgreedTermsRecord(Instant.parse(payload.agreedAt()), payload.agreedTerms()));
    }

    /**
     * 가입 완료 응답 유실 시 동일 가입 요청의 '다시 확인하기' 재시도를 복구하기 위한 최소 식별 정보를 단기 보관한다.
     */
    public void saveCompletedSignup(String signupId, CompletedSignupRecord record, Duration ttl) {
        if (ttl == null || ttl.toMillis() <= 0) {
            return;
        }
        stringRedisTemplate.opsForValue().set(
            COMPLETED_KEY_PREFIX + signupId,
            jsonMapper.writeValueAsString(record),
            ttl
        );
    }

    /** 가입 완료 응답 복구 기록({signup}:completed:{signupId})을 조회한다. */
    public Optional<CompletedSignupRecord> findCompletedSignup(String signupId) {
        String raw = stringRedisTemplate.opsForValue().get(COMPLETED_KEY_PREFIX + signupId);
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(jsonMapper.readValue(raw, CompletedSignupRecord.class));
    }

    /**
     * 가입 요청 상세·약관 동의 키를 삭제하고, 아이디 점유 키는 현재 signupId 소유일 때만 안전하게 해제한다.
     */
    public void releaseReservation(String signupId, String loginId) {
        stringRedisTemplate.execute(
            RELEASE_SIGNUP_SCRIPT,
            List.of(
                REQUEST_KEY_PREFIX + signupId,
                TERMS_KEY_PREFIX + signupId,
                LOGIN_ID_KEY_PREFIX + loginId
            ),
            signupId
        );
    }

    /** 외부 서비스로 노출하는 가입 예약 정보 */
    public record SignupReservation(
        String loginId,
        String passwordHash,
        String refreshTokenHash,
        Instant expiresAt
    ) {
    }

    /** 외부 서비스로 노출하는 약관 동의 기록 */
    public record AgreedTermsRecord(
        Instant agreedAt,
        Map<TermsCode, String> agreedTerms
    ) {
    }

    /** 외부 서비스로 노출하는 가입 완료 응답 복구 기록 (개인정보·토큰 평문 미포함) */
    public record CompletedSignupRecord(
        String identityVerificationId,
        Long memberSn,
        String resumeLoginId
    ) {
    }

    /** Valkey에 JSON 문자열로 저장되는 가입 요청 상세 페이로드 */
    record SignupReservationPayload(
        String loginId,
        String passwordHash,
        String refreshTokenHash,
        String expiresAt
    ) {
    }

    /** Valkey에 별도 키({signup}:terms:{signupId})로 저장되는 약관 동의 페이로드 */
    record TermsAgreementPayload(
        String agreedAt,
        Map<TermsCode, String> agreedTerms
    ) {
    }
}
