package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.event.PinLockedEventPublisher;
import com.br.user.repository.MemberRepository;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * PIN 인증(API-USR-09) 전용 DB 트랜잭션 서비스.
 *
 * <p>설계 원칙:
 * <ul>
 *   <li>BCrypt 검증은 DB 커넥션/락 점유를 피하기 위해 트랜잭션 밖({@link PinApprovalService})에서 수행한다.</li>
 *   <li>실패 횟수 증가·잠금 기록 트랜잭션 내부에서 {@link BusinessException}을 던지면 DB 변경이 롤백되므로,
 *       이 서비스는 항상 결과 객체({@link PinVerificationOutcome})를 반환해 커밋을 보장한다.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class PinApprovalPersistenceService {

    public static final int MAX_PIN_FAILURES = 5;

    private final MemberRepository memberRepository;
    private final PinLockedEventPublisher pinLockedEventPublisher;

    /**
     * PIN 검증 전 회원의 ACTIVE 상태·PIN 설정 여부·잠금 여부를 확인하고 현재 PIN 해시를 조회한다.
     */
    @Transactional(readOnly = true)
    public String loadPinHashForVerification(long memberSn) {
        Member member = memberRepository.findById(memberSn)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.UNAUTHENTICATED));
        validateActiveAndUnlockedPin(member);
        return member.getPinHash();
    }

    /**
     * 짧은 비관적 쓰기 락({@code FOR UPDATE})으로 최신 회원 상태를 재확인하고
     * PIN 검증 결과(성공 시 실패 횟수 0 초기화, 실패 시 카운트 증가 및 5회 도달 시 잠금)를 커밋한다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PinVerificationOutcome recordVerificationOutcome(
        long memberSn,
        String expectedPinHash,
        boolean matched,
        Instant now
    ) {
        Member member = memberRepository.findByIdForUpdate(memberSn).orElse(null);
        if (member == null) {
            return PinVerificationOutcome.unauthenticated();
        }
        if (member.getSttsCd() != MemberStatus.ACTIVE) {
            return PinVerificationOutcome.forbidden();
        }
        if (member.getPinHash() == null || member.getPinHash().isBlank()) {
            return PinVerificationOutcome.pinNotSet();
        }
        if (member.getPinLckDt() != null || member.getPinFailCnt() >= MAX_PIN_FAILURES) {
            return PinVerificationOutcome.locked();
        }
        if (!expectedPinHash.equals(member.getPinHash())) {
            return PinVerificationOutcome.pinChanged();
        }

        if (matched) {
            if (member.getPinFailCnt() > 0) {
                int updated = memberRepository.resetPinFailCountIfMatches(memberSn, expectedPinHash, now);
                if (updated != 1) {
                    return PinVerificationOutcome.pinChanged();
                }
            }
            return PinVerificationOutcome.success();
        }

        int currentFailCnt = member.getPinFailCnt();
        int nextFailCnt = currentFailCnt + 1;
        Instant lockDt = nextFailCnt >= MAX_PIN_FAILURES ? now : null;
        int updated = memberRepository.recordPinFailureIfMatches(
            memberSn,
            expectedPinHash,
            currentFailCnt,
            nextFailCnt,
            lockDt,
            now
        );
        if (updated != 1) {
            return PinVerificationOutcome.pinChanged();
        }
        if (nextFailCnt >= MAX_PIN_FAILURES) {
            pinLockedEventPublisher.publishPinLocked(memberSn, now);
            return PinVerificationOutcome.locked();
        }
        return PinVerificationOutcome.mismatch(MAX_PIN_FAILURES - nextFailCnt);
    }

    private static void validateActiveAndUnlockedPin(Member member) {
        if (member.getSttsCd() != MemberStatus.ACTIVE) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        if (member.getPinHash() == null || member.getPinHash().isBlank()) {
            throw new BusinessException(UserErrorCode.PIN_NOT_SET);
        }
        if (member.getPinLckDt() != null || member.getPinFailCnt() >= MAX_PIN_FAILURES) {
            throw new BusinessException(UserErrorCode.PIN_LOCKED);
        }
    }

    public enum OutcomeType {
        SUCCESS,
        MISMATCH,
        LOCKED,
        PIN_NOT_SET,
        PIN_CHANGED,
        FORBIDDEN,
        UNAUTHENTICATED
    }

    public record PinVerificationOutcome(OutcomeType type, int remainingAttempts) {
        public static PinVerificationOutcome success() {
            return new PinVerificationOutcome(OutcomeType.SUCCESS, MAX_PIN_FAILURES);
        }

        public static PinVerificationOutcome mismatch(int remainingAttempts) {
            return new PinVerificationOutcome(OutcomeType.MISMATCH, remainingAttempts);
        }

        public static PinVerificationOutcome locked() {
            return new PinVerificationOutcome(OutcomeType.LOCKED, 0);
        }

        public static PinVerificationOutcome pinNotSet() {
            return new PinVerificationOutcome(OutcomeType.PIN_NOT_SET, 0);
        }

        public static PinVerificationOutcome pinChanged() {
            return new PinVerificationOutcome(OutcomeType.PIN_CHANGED, 0);
        }

        public static PinVerificationOutcome forbidden() {
            return new PinVerificationOutcome(OutcomeType.FORBIDDEN, 0);
        }

        public static PinVerificationOutcome unauthenticated() {
            return new PinVerificationOutcome(OutcomeType.UNAUTHENTICATED, 0);
        }
    }
}
