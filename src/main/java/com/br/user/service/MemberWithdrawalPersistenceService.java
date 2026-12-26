package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.entity.TermsAgreement;
import com.br.user.entity.TermsCode;
import com.br.user.event.UserWithdrawnEventPublisher;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.TermsAgreementRepository;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * API-USR-22 회원 탈퇴 DB 트랜잭션 전담 서비스.
 *
 * <p>회원 상태 전환(ACTIVE → WITHDRAWN), 기록 보관 동의(WITHDRAW_RETENTION) 저장,
 * 그리고 EVT-13({@code user-withdrawn}) 발행 경계 호출을 단일 트랜잭션으로 묶어
 * WBS 3.2.7 Outbox 전환 시 업무 데이터와 이벤트가 원자 커밋되도록 보장한다.
 */
@Service
@RequiredArgsConstructor
public class MemberWithdrawalPersistenceService {

    private final MemberRepository memberRepository;
    private final TermsAgreementRepository termsAgreementRepository;
    private final UserWithdrawnEventPublisher userWithdrawnEventPublisher;

    @Transactional(readOnly = true)
    public void validateActiveMember(long memberSn) {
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
    }

    @Transactional
    public void withdrawMemberWithConsent(long memberSn, Instant now) {
        String actor = "MBR:" + memberSn;
        int updated = memberRepository.withdrawActiveMember(memberSn, actor, now);
        if (updated != 1) {
            throw new BusinessException(CommonErrorCode.INVALID_STATE);
        }

        TermsAgreement retentionConsent = TermsAgreement.builder()
            .mbrSn(memberSn)
            .trmsCd(TermsCode.WITHDRAW_RETENTION)
            .trmsVer(TermsCatalog.CURRENT_VERSION)
            .agreYn(true)
            .agreDt(now)
            .frstRgtrId(actor)
            .crtDt(now)
            .lastMdfrId(actor)
            .mdfcnDt(now)
            .build();
        termsAgreementRepository.save(retentionConsent);

        // Outbox 원자 커밋 경계 (3.2.7에서 EventPublisher Outbox 구현체로 교체)
        userWithdrawnEventPublisher.publishUserWithdrawn(memberSn, now);
    }
}
