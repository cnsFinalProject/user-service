package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.ConsumePinApprovalRequest;
import com.br.user.dto.ConsumePinApprovalResponse;
import com.br.user.dto.PinApprovalPurpose;
import com.br.user.dto.PinApprovalRequest;
import com.br.user.dto.PinApprovalResponse;
import com.br.user.repository.PinApprovalTokenRepository;
import com.br.user.repository.PinApprovalTokenRepository.ConsumeResult;
import com.br.user.service.PinApprovalPersistenceService.PinVerificationOutcome;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * PIN 인증·1회용 승인 토큰 발급(API-USR-09) 및 내부 원자 소비(INT-USR-03) 서비스 (WBS 3.2.6.2).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PinApprovalService {

    /** 1회용 PIN 승인 토큰 유효 시간 (API 명세서 가안: 3분). */
    public static final Duration APPROVAL_TOKEN_TTL = Duration.ofMinutes(3);

    /** INT-USR-03 동일 operationId 재시도 결과 보존 시간 (10분). */
    public static final Duration CONSUME_IDEMPOTENCY_TTL = Duration.ofMinutes(10);

    private final PinApprovalPersistenceService persistenceService;
    private final PinApprovalTokenRepository tokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    /**
     * API-USR-09 / F-TR-02·04·F-USR-15 PIN 검증 및 1회용 승인 토큰 발급.
     */
    public PinApprovalResponse issueApprovalToken(long memberSn, PinApprovalRequest request) {
        validatePurposeAndTargetId(request.purpose(), request.targetId());

        // 1단계: PIN 검증 전 현재 승인 세대 확보 (검증 도중 PIN 변경으로 세대가 바뀌면 발급 차단)
        final String expectedGeneration;
        try {
            expectedGeneration = tokenRepository.currentGeneration(memberSn);
        } catch (DataAccessException e) {
            log.error("PIN 승인 세대 조회 중 Valkey 오류가 발생했습니다. memberSn={}, purpose={}",
                memberSn, request.purpose(), e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }

        // 2단계: 현재 PIN 해시 및 잠금 여부 조회 (readOnly)
        String loadedPinHash = persistenceService.loadPinHashForVerification(memberSn);

        // 3단계: 트랜잭션 밖에서 BCrypt 검증
        boolean matched = passwordEncoder.matches(request.pin(), loadedPinHash);

        // 4단계: 짧은 FOR UPDATE 독립 트랜잭션에서 실패 카운트/잠금 기록 커밋 (예외 미발생)
        Instant now = Instant.now(clock);
        PinVerificationOutcome outcome = persistenceService.recordVerificationOutcome(
            memberSn, loadedPinHash, matched, now
        );

        // 5단계: 커밋 후 결과 분기
        switch (outcome.type()) {
            case UNAUTHENTICATED -> throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
            case FORBIDDEN -> throw new BusinessException(CommonErrorCode.FORBIDDEN);
            case PIN_NOT_SET -> throw new BusinessException(UserErrorCode.PIN_NOT_SET);
            case LOCKED -> {
                log.info("PIN 잠금 상태로 인증이 거절되었습니다. memberSn={}, purpose={}", memberSn, request.purpose());
                throw new BusinessException(UserErrorCode.PIN_LOCKED);
            }
            case PIN_CHANGED -> throw new BusinessException(CommonErrorCode.INVALID_STATE);
            case MISMATCH -> throw new BusinessException(
                UserErrorCode.PIN_MISMATCH,
                Map.of("remainingAttempts", outcome.remainingAttempts())
            );
            case SUCCESS -> {
                final String approvalToken;
                try {
                    approvalToken = tokenRepository.issueIfGenerationMatches(
                        memberSn,
                        request.purpose(),
                        request.targetId(),
                        expectedGeneration,
                        now,
                        APPROVAL_TOKEN_TTL
                    ).orElseThrow(() -> new BusinessException(CommonErrorCode.INVALID_STATE));
                } catch (DataAccessException e) {
                    log.error("PIN 승인 토큰 발급 중 Valkey 오류가 발생했습니다. memberSn={}, purpose={}",
                        memberSn, request.purpose(), e);
                    throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
                }
                return new PinApprovalResponse(approvalToken, now.plus(APPROVAL_TOKEN_TTL));
            }
        }
        throw new IllegalStateException("처리할 수 없는 PIN 검증 결과입니다: " + outcome.type());
    }

    /**
     * INT-USR-03 / F-TR-02·04 PIN 승인 토큰 1회 원자 소비 (같은 operationId 재시도는 첫 결과 보존).
     */
    public ConsumePinApprovalResponse consumeApprovalToken(ConsumePinApprovalRequest request) {
        validatePurposeAndTargetId(request.purpose(), request.targetId());

        Instant now = Instant.now(clock);
        final ConsumeResult result;
        try {
            result = tokenRepository.consume(
                request.userId(),
                request.approvalToken(),
                request.purpose(),
                request.targetId(),
                request.operationId(),
                now,
                CONSUME_IDEMPOTENCY_TTL
            );
        } catch (DataAccessException e) {
            log.error("PIN 승인 토큰 소비 중 Valkey 오류가 발생했습니다. userId={}, purpose={}, operationId={}",
                request.userId(), request.purpose(), request.operationId(), e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return new ConsumePinApprovalResponse(result.valid(), result.reason());
    }

    private static void validatePurposeAndTargetId(PinApprovalPurpose purpose, Long targetId) {
        if (purpose == PinApprovalPurpose.CHANGE_PIN) {
            if (targetId != null) {
                throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
            }
            return;
        }
        if (targetId == null || targetId <= 0) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
    }
}
