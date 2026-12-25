package com.br.user.service;

import com.br.user.entity.IdentityVerification;
import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.IdentityVerificationRepository;
import com.br.user.repository.MemberRepository;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 서명자 본인인증 CI 대조(INT-USR-04) 전용 DB 트랜잭션 서비스 (WBS 3.2.6.2).
 *
 * <p>P1 원칙 준수: 포트원 외부 호출은 {@link SignerIdentityCheckService}에서 트랜잭션 밖으로 수행하고,
 * 이 서비스는 회원 CI 조회와 {@code tb_onslf_cert_l}(목적 {@code SIGN}) 감사 이력 기록·재시도 판정만 짧게 담당한다.
 */
@Service
@RequiredArgsConstructor
public class SignerIdentityCheckPersistenceService {

    private static final String PORTONE_PROVIDER_CODE = "PORTONE";
    private static final String RESULT_SUCCESS = "SUCCESS";

    private final MemberRepository memberRepository;
    private final IdentityVerificationRepository identityVerificationRepository;

    @Transactional(readOnly = true)
    public Optional<String> findActiveMemberCiHash(long userId) {
        return memberRepository.findById(userId)
            .filter(member -> member.getSttsCd() == MemberStatus.ACTIVE)
            .map(Member::getCiHash)
            .filter(ciHash -> ciHash != null && !ciHash.isBlank());
    }

    /**
     * 서명자 본인인증 감사 이력({@code tb_onslf_cert_l})을 기록하거나 동일 회원·동일 SIGN 목적의
     * 정상 재시도인지 검증한다. 타 회원 또는 다른 목적(SIGNUP·RESET_PASSWORD 등)으로 이미 사용된
     * 인증 거래 ID는 재사용(Replay)으로 간주해 {@code false}를 반환한다.
     */
    @Transactional
    public boolean recordOrVerifySignHistory(
        long userId,
        String expectedCiHash,
        String identityVerificationId,
        Instant verifiedAt,
        Instant now
    ) {
        boolean activeAndMatched = memberRepository.findById(userId)
            .filter(member -> member.getSttsCd() == MemberStatus.ACTIVE)
            .map(Member::getCiHash)
            .filter(expectedCiHash::equals)
            .isPresent();
        if (!activeAndMatched) {
            return false;
        }

        int inserted = identityVerificationRepository.insertIgnore(
            userId,
            IdentityVerificationPurpose.SIGN.name(),
            PORTONE_PROVIDER_CODE,
            identityVerificationId,
            RESULT_SUCCESS,
            verifiedAt,
            now
        );
        if (inserted == 1) {
            return true;
        }
        return identityVerificationRepository
            .findByOffrCdAndOffrDlngIdForShare(PORTONE_PROVIDER_CODE, identityVerificationId)
            .map(record -> isSameSignerSignRetry(record, userId))
            .orElse(false);
    }

    private static boolean isSameSignerSignRetry(IdentityVerification record, long userId) {
        return Objects.equals(record.getMbrSn(), userId)
            && record.getPrpsCd() == IdentityVerificationPurpose.SIGN
            && RESULT_SUCCESS.equals(record.getRsltCd());
    }
}
