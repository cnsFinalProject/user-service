package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.TradeAccountCandidate;
import com.br.user.client.TradeAccountClient;
import com.br.user.dto.AccountCandidatePurpose;
import com.br.user.dto.AccountCandidatesResponse;
import com.br.user.dto.AccountView;
import com.br.user.entity.Member;
import com.br.user.entity.MemberBankAccount;
import com.br.user.entity.MemberBankAccountStatus;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberBankAccountRepository;
import com.br.user.repository.MemberRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * API-USR-06 주계좌 후보 조회 서비스.
 *
 * <p>외부(trade-service) 호출은 DB 트랜잭션 밖에서 수행하며, 회원 상태와 조회 목적(SIGNUP/CHANGE)의
 * 권한 경계를 서버에서 강제한다.
 */
@Service
@RequiredArgsConstructor
public class AccountCandidateService {

    /** PENDING 가입 대기 유효 기한: 7일 (V2__init.sql 기준) */
    private static final Duration PENDING_EXPIRATION = Duration.ofDays(7);

    private final MemberRepository memberRepository;
    private final MemberBankAccountRepository memberBankAccountRepository;
    private final TradeAccountClient tradeAccountClient;
    private final Clock clock;

    /**
     * API-USR-06: 본인 명의 주계좌 후보 목록을 조회한다.
     *
     * @param rawUserId Gateway가 주입한 X-User-Id 헤더(회원 일련번호)
     * @param rawPurpose 조회 목적 쿼리 파라미터(SIGNUP | CHANGE)
     * @return 본인 명의 계좌 후보 목록(계좌번호 원문 미포함)
     */
    public AccountCandidatesResponse listCandidates(String rawUserId, String rawPurpose) {
        Long memberSn = parseMemberSn(rawUserId);
        AccountCandidatePurpose purpose = AccountCandidatePurpose.fromRaw(rawPurpose);
        if (purpose == null) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }

        Member member = memberRepository.findById(memberSn)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.UNAUTHENTICATED));

        validateMemberStatusForPurpose(member, purpose, Instant.now(clock));

        List<TradeAccountCandidate> candidates = tradeAccountClient.listAccountCandidates(memberSn);
        String primaryFintechUseNum = purpose == AccountCandidatePurpose.CHANGE
            ? memberBankAccountRepository.findByMbrSnAndRprsYnTrueAndSttsCd(memberSn, MemberBankAccountStatus.ACTIVE)
                .map(MemberBankAccount::getFntcUtztnNo).orElse(null)
            : null;
        List<AccountView> items = candidates.stream()
            .filter(c -> AccountHolderMatcher.isSameHolderName(member.getRlnm(), c.holderName()))
            .filter(c -> primaryFintechUseNum == null || !primaryFintechUseNum.equals(c.fintechUseNum()))
            .map(c -> new AccountView(
                c.accountRef(),
                c.bankCode(),
                c.bankName(),
                c.productName(),
                c.maskedNumber()
            ))
            .toList();

        return new AccountCandidatesResponse(items);
    }

    private void validateMemberStatusForPurpose(Member member, AccountCandidatePurpose purpose, Instant now) {
        Instant pendingCutoff = now.minus(PENDING_EXPIRATION);
        MemberStatus status = member.getSttsCd();

        if (status == MemberStatus.EXPIRED || member.isPendingExpired(pendingCutoff)) {
            throw new BusinessException(UserErrorCode.SIGNUP_EXPIRED);
        }

        if (purpose == AccountCandidatePurpose.SIGNUP) {
            if (status != MemberStatus.PENDING) {
                throw new BusinessException(CommonErrorCode.FORBIDDEN);
            }
            return;
        }

        // purpose == CHANGE: 정식 회원(ACTIVE) 전용
        if (status == MemberStatus.PENDING) {
            throw new BusinessException(CommonErrorCode.ONBOARDING_INCOMPLETE, Map.of("nextStep", "ACCOUNT"));
        }
        if (status != MemberStatus.ACTIVE) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
    }

    private static Long parseMemberSn(String rawUserId) {
        if (rawUserId == null || rawUserId.isBlank()) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        try {
            long parsed = Long.parseLong(rawUserId.strip());
            if (parsed <= 0) {
                throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
    }
}
