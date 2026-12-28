package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.AccountView;
import com.br.user.dto.MeResponse;
import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberBankAccount;
import com.br.user.entity.MemberBankAccountStatus;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberBankAccountRepository;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * API-USR-19 내 정보 조회(GET /api/v1/me) 서비스.
 *
 * <p>주계좌는 user DB(tb_mbr_bacnt_m)에 저장된 활성 대표계좌만 조회하며 trade-service를 다시 호출하지 않는다.
 * PENDING(7일 이내) 및 ACTIVE 회원을 허용한다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MeQueryService {

    private static final Duration PENDING_EXPIRATION = Duration.ofDays(7);
    private static final int PIN_LOCK_THRESHOLD = 5;

    private final MemberRepository memberRepository;
    private final MemberCredentialRepository memberCredentialRepository;
    private final MemberBankAccountRepository memberBankAccountRepository;
    private final PiiCryptoService piiCryptoService;
    private final Clock clock;

    public MeResponse getMe(long memberSn) {
        if (memberSn <= 0) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }

        Member member = memberRepository.findById(memberSn)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.UNAUTHENTICATED));

        Instant now = Instant.now(clock);
        MemberStatus status = member.getSttsCd();
        if (status == MemberStatus.SUSPENDED) {
            throw new BusinessException(UserErrorCode.ACCOUNT_SUSPENDED);
        }
        if (status == MemberStatus.WITHDRAWN
            || status == MemberStatus.EXPIRED
            || member.isPendingExpired(now.minus(PENDING_EXPIRATION))) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }

        String loginId = memberCredentialRepository
            .findByMbrSnAndCertTypeCd(memberSn, CredentialType.LOCAL)
            .map(MemberCredential::getLgnId)
            .orElse(null);

        boolean kakaoLinked = memberCredentialRepository
            .existsByMbrSnAndCertTypeCd(memberSn, CredentialType.KAKAO);

        String phoneMasked = member.getTelnoEnc() != null
            ? PersonalInfoMasker.maskPhone(piiCryptoService.decryptPhone(member.getTelnoEnc()))
            : null;

        AccountView primaryAccount = memberBankAccountRepository
            .findByMbrSnAndRprsYnTrueAndSttsCd(memberSn, MemberBankAccountStatus.ACTIVE)
            .map(this::toAccountView)
            .orElse(null);

        String nextStep = status == MemberStatus.PENDING ? "ACCOUNT" : "NONE";
        boolean pinSet = member.getPinHash() != null && !member.getPinHash().isBlank();
        int pinFailedCount = member.getPinFailCnt();
        boolean pinLocked = member.getPinLckDt() != null || pinFailedCount >= PIN_LOCK_THRESHOLD;

        return new MeResponse(
            member.getSn(),
            loginId,
            status.name(),
            nextStep,
            member.getRlnm(),
            phoneMasked,
            member.getBrdt(),
            primaryAccount,
            pinSet,
            pinLocked,
            pinFailedCount,
            kakaoLinked
        );
    }

    private AccountView toAccountView(MemberBankAccount account) {
        String storedNumber = piiCryptoService.decryptAccountNumber(account.getBacntNoEnc());
        String maskedNumber = storedNumber.contains("*")
            ? storedNumber
            : PersonalInfoMasker.maskAccountNumber(storedNumber);
        return new AccountView(
            "acct_" + account.getSn(),
            account.getBankCd(),
            BankCodeCatalog.resolveName(account.getBankCd()),
            null,
            maskedNumber
        );
    }
}
