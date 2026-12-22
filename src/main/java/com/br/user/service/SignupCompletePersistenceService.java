package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.ResolvedPrimaryAccount;
import com.br.user.entity.Member;
import com.br.user.entity.MemberBankAccount;
import com.br.user.entity.MemberBankAccountStatus;
import com.br.user.entity.MemberStatus;
import com.br.user.entity.TermsAgreement;
import com.br.user.entity.TermsCode;
import com.br.user.repository.MemberBankAccountRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.TermsAgreementRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * API-USR-08 가입 완료 DB 단일 트랜잭션 확정 전담 서비스.
 * 외부 계좌 검증·BCrypt 해시·JWT 서명은 트랜잭션 밖(SignupCompleteService)에서 끝내고,
 * 여기서는 조건부 ACTIVE 전환 성공 시에만 대표계좌 1건과 오픈뱅킹 약관 동의 2건을 원자 저장한다.
 */
@Service
@RequiredArgsConstructor
public class SignupCompletePersistenceService {

    private final MemberRepository memberRepository;
    private final MemberBankAccountRepository memberBankAccountRepository;
    private final TermsAgreementRepository termsAgreementRepository;

    @Transactional
    public void activateMemberWithPrimaryAccount(
        Long memberSn,
        String pinHash,
        ResolvedPrimaryAccount account,
        byte[] accountNumberEnc,
        String accountNumberHash,
        Map<TermsCode, String> validatedConsents,
        Instant now,
        Duration pendingExpiration
    ) {
        Instant pendingCutoff = now.minus(pendingExpiration);
        String actor = "MBR:" + memberSn;

        int updated = memberRepository.activatePendingMember(memberSn, pinHash, pendingCutoff, now, actor);
        if (updated == 0) {
            Member reloaded = memberRepository.findById(memberSn)
                .orElseThrow(() -> new BusinessException(CommonErrorCode.UNAUTHENTICATED));
            if (reloaded.getSttsCd() == MemberStatus.ACTIVE) {
                throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
            }
            if (reloaded.getSttsCd() == MemberStatus.EXPIRED || reloaded.isPendingExpired(pendingCutoff)) {
                throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
            }
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }

        memberBankAccountRepository.saveAndFlush(MemberBankAccount.builder()
            .mbrSn(memberSn)
            .bankCd(account.bankCode())
            .bacntNoEnc(accountNumberEnc)
            .bacntNoHash(accountNumberHash)
            .dpstrNm(account.holderName().strip())
            .idntyDt(account.verifiedAt() != null ? account.verifiedAt() : now)
            .fntcUtztnNo(account.fintechUseNum())
            .rprsYn(true)
            .sttsCd(MemberBankAccountStatus.ACTIVE)
            .frstRgtrId(actor)
            .crtDt(now)
            .lastMdfrId(actor)
            .mdfcnDt(now)
            .build());

        List<TermsAgreement> agreements = new ArrayList<>();
        for (Map.Entry<TermsCode, String> entry : validatedConsents.entrySet()) {
            agreements.add(TermsAgreement.builder()
                .mbrSn(memberSn)
                .trmsCd(entry.getKey())
                .trmsVer(entry.getValue())
                .agreYn(true)
                .agreDt(now)
                .frstRgtrId(actor)
                .crtDt(now)
                .lastMdfrId(actor)
                .mdfcnDt(now)
                .build());
        }
        termsAgreementRepository.saveAllAndFlush(agreements);
    }
}
