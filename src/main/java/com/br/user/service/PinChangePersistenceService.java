package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberRepository;
import java.time.Instant;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * API-USR-23 PIN 변경 DB 트랜잭션 전담 서비스.
 */
@Service
@RequiredArgsConstructor
public class PinChangePersistenceService {

    private static final int PIN_LOCK_THRESHOLD = 5;

    private final MemberRepository memberRepository;

    @Transactional(readOnly = true)
    public ActivePinMember loadActiveMemberForPinChange(long memberSn) {
        Member member = memberRepository.findById(memberSn)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.UNAUTHENTICATED));

        MemberStatus status = member.getSttsCd();
        if (status == MemberStatus.SUSPENDED) {
            throw new BusinessException(UserErrorCode.ACCOUNT_SUSPENDED);
        }
        if (status == MemberStatus.WITHDRAWN || status == MemberStatus.EXPIRED) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        if (status != MemberStatus.ACTIVE) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        if (member.getPinHash() == null || member.getPinHash().isBlank()) {
            throw new BusinessException(UserErrorCode.PIN_NOT_SET);
        }
        if (member.getPinLckDt() != null || member.getPinFailCnt() >= PIN_LOCK_THRESHOLD) {
            throw new BusinessException(UserErrorCode.PIN_LOCKED);
        }
        return new ActivePinMember(member.getSn(), member.getPinHash(), member.getBrdt());
    }

    @Transactional
    public boolean updatePinHashIfMatches(
        long memberSn,
        String expectedPinHash,
        String newPinHash,
        Instant now
    ) {
        int updated = memberRepository.updatePinHashIfMatches(
            memberSn,
            expectedPinHash,
            newPinHash,
            "MBR:" + memberSn,
            now
        );
        return updated == 1;
    }

    public record ActivePinMember(
        Long memberSn,
        String pinHash,
        LocalDate birthDate
    ) {
    }
}
