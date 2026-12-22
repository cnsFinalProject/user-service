package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.user.entity.CredentialType;
import com.br.user.entity.IdentityVerification;
import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.IdentityVerificationRepository;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 공용 본인인증 확인 토큰 발급(API-USR-16) 전용 DB 트랜잭션 서비스.
 *
 * <p>P1 원칙 준수: 포트원 외부 호출은 {@link IdentityVerificationTokenService}에서 트랜잭션 밖으로 수행하고,
 * 이 서비스는 회원 CI 대조 조회와 감사 이력(tb_onslf_cert_l) 저장 트랜잭션만 짧게 담당한다.
 */
@Service
@RequiredArgsConstructor
public class IdentityVerificationPersistenceService {

    private static final String PORTONE_PROVIDER_CODE = "PORTONE";
    private static final String RESULT_SUCCESS = "SUCCESS";

    private final MemberRepository memberRepository;
    private final MemberCredentialRepository memberCredentialRepository;
    private final IdentityVerificationRepository identityVerificationRepository;

    @Transactional(readOnly = true)
    public Optional<Member> findActiveMemberById(Long memberSn) {
        return memberRepository.findById(memberSn)
            .filter(member -> member.getSttsCd() == MemberStatus.ACTIVE);
    }

    @Transactional(readOnly = true)
    public Optional<Member> findActiveMemberByCiHash(String ciHash) {
        return memberRepository.findByCiHash(ciHash)
            .filter(member -> member.getSttsCd() == MemberStatus.ACTIVE);
    }

    @Transactional(readOnly = true)
    public Optional<Member> findActiveLocalMemberByLoginId(String loginId) {
        return memberCredentialRepository.findByLgnId(loginId)
            .filter(credential -> credential.getCertTypeCd() == CredentialType.LOCAL)
            .flatMap(credential -> findActiveMemberById(credential.getMbrSn()));
    }

    /**
     * 본인인증 감사 이력(tb_onslf_cert_l)에 성공 기록을 저장한다.
     * (offr_cd, offr_dlng_id) 유일 제약 위반 시 이미 소비된 인증 ID이므로 422 IDENTITY_NOT_VERIFIED를 던진다.
     */
    @Transactional
    public void recordVerificationSuccess(
        Long memberSn,
        IdentityVerificationPurpose purpose,
        String identityVerificationId,
        Instant verifiedAt,
        Instant now
    ) {
        try {
            identityVerificationRepository.saveAndFlush(
                IdentityVerification.builder()
                    .mbrSn(memberSn)
                    .prpsCd(purpose)
                    .offrCd(PORTONE_PROVIDER_CODE)
                    .offrDlngId(identityVerificationId)
                    .rsltCd(RESULT_SUCCESS)
                    .idntyDt(verifiedAt)
                    .crtDt(now)
                    .build()
            );
        } catch (DataIntegrityViolationException e) {
            throw new BusinessException(UserErrorCode.IDENTITY_NOT_VERIFIED);
        }
    }
}
