package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.user.client.VerifiedIdentity;
import com.br.user.entity.CredentialType;
import com.br.user.entity.IdentityVerification;
import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.entity.TermsAgreement;
import com.br.user.entity.TermsCode;
import com.br.user.repository.IdentityVerificationRepository;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.SignupReservationRepository.AgreedTermsRecord;
import com.br.user.repository.SignupReservationRepository.SignupReservation;
import com.br.user.repository.TermsAgreementRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * API-USR-05 본인인증 완료 후 DB 단일 트랜잭션 확정을 전담하는 내부 서비스.
 * 외부 포트원 HTTP 호출(SignupService)과 DB 트랜잭션 경계를 분리해 커넥션 점유를 최소화한다(P1).
 */
@Service
@RequiredArgsConstructor
public class SignupPersistenceService {

    private static final String PROVIDER_PORTONE = "PORTONE";
    private static final String RESULT_SUCCESS = "SUCCESS";

    private final MemberRepository memberRepository;
    private final MemberCredentialRepository memberCredentialRepository;
    private final TermsAgreementRepository termsAgreementRepository;
    private final IdentityVerificationRepository identityVerificationRepository;

    /**
     * 동일 CI 판정·만료 PENDING 정리·아이디 점유 재확인·4개 테이블 단일 트랜잭션 저장을 수행한다.
     */
    @Transactional
    public ConfirmedSignup confirmPendingMember(
        SignupReservation reservation,
        AgreedTermsRecord agreedTerms,
        VerifiedIdentity verified,
        String ciHash,
        String phoneHash,
        byte[] phoneEnc,
        Instant now,
        Duration pendingExpiration
    ) {
        Instant pendingCutoff = now.minus(pendingExpiration);

        // 1단계: 동일 CI 기존 회원 판정
        Optional<Member> existingByCi = memberRepository.findByCiHash(ciHash);
        if (existingByCi.isPresent()) {
            Member existing = existingByCi.get();
            if (existing.getSttsCd() == MemberStatus.PENDING && !existing.isPendingExpired(pendingCutoff)) {
                String resumeLoginId = memberCredentialRepository
                    .findByMbrSnAndCertTypeCd(existing.getSn(), CredentialType.LOCAL)
                    .map(MemberCredential::getLgnId)
                    .orElseThrow(() -> new BusinessException(UserErrorCode.DUPLICATE_IDENTITY));
                return new ConfirmedSignup(existing.getSn(), existing.getCrtDt(), resumeLoginId);
            }
            if (existing.isPendingExpired(pendingCutoff)) {
                expirePendingOrThrowDuplicate(existing.getSn(), pendingCutoff, now, true);
            } else {
                throw duplicateIdentityException(existing);
            }
        }

        // 2단계: 로그인 아이디 점유 재확인 (7일 경과 PENDING은 만료 처리 후 해제, 스냅샷상 이미 EXPIRED면 멱등 정리 후 통과)
        Optional<MemberCredential> existingCredential = memberCredentialRepository.findByLgnId(reservation.loginId());
        if (existingCredential.isPresent()) {
            Long ownerSn = existingCredential.get().getMbrSn();
            Optional<Member> owner = memberRepository.findById(ownerSn);
            if (owner.isEmpty() || owner.get().getSttsCd() == MemberStatus.EXPIRED) {
                memberCredentialRepository.deleteByMbrSn(ownerSn);
                memberCredentialRepository.flush();
            } else if (owner.get().isPendingExpired(pendingCutoff)) {
                int expired = memberRepository.expirePendingIfEligible(ownerSn, pendingCutoff, now);
                if (expired == 0) {
                    // MariaDB REPEATABLE READ 스냅샷 오판을 막기 위해 Current Read로 최신 상태를 확인한다.
                    Member reloadedOwner = memberRepository.findByIdForUpdate(ownerSn).orElse(null);
                    if (reloadedOwner == null || reloadedOwner.getSttsCd() == MemberStatus.EXPIRED) {
                        memberCredentialRepository.deleteByMbrSn(ownerSn);
                        memberCredentialRepository.flush();
                    } else {
                        throw new BusinessException(UserErrorCode.LOGIN_ID_TAKEN);
                    }
                } else {
                    memberCredentialRepository.deleteByMbrSn(ownerSn);
                    memberCredentialRepository.flush();
                }
            } else {
                throw new BusinessException(UserErrorCode.LOGIN_ID_TAKEN);
            }
        }

        // 2-1단계: 전화번호 해시 점유 재확인 (7일 경과 PENDING은 만료 처리 후 해제, 이미 EXPIRED 스냅샷 잔존이면 통과)
        Optional<Member> existingByPhone = memberRepository.findByTelnoHash(phoneHash);
        if (existingByPhone.isPresent()) {
            Member phoneOwner = existingByPhone.get();
            if (phoneOwner.getSttsCd() == MemberStatus.EXPIRED) {
                // 동일 트랜잭션 스냅샷에서 이미 만료 커밋된 회원이 재조회된 경우이므로 통과한다.
            } else if (phoneOwner.isPendingExpired(pendingCutoff)) {
                // 다른 CI의 전화번호 점유 경로에서는 타인의 maskedLoginId를 절대 노출하지 않는다.
                expirePendingOrThrowDuplicate(phoneOwner.getSn(), pendingCutoff, now, false);
            } else {
                throw new BusinessException(UserErrorCode.DUPLICATE_IDENTITY);
            }
        }

        // 3단계: 신규 PENDING 회원 및 4개 테이블 단일 트랜잭션 저장
        Member savedMember = memberRepository.saveAndFlush(Member.builder()
            .rlnm(verified.name().strip())
            .brdt(verified.birthDate())
            .telnoEnc(phoneEnc)
            .telnoHash(phoneHash)
            .ciHash(ciHash)
            .sttsCd(MemberStatus.PENDING)
            .crtDt(now)
            .mdfcnDt(now)
            .build());

        memberCredentialRepository.saveAndFlush(MemberCredential.builder()
            .mbrSn(savedMember.getSn())
            .certTypeCd(CredentialType.LOCAL)
            .lgnId(reservation.loginId())
            .pswdHash(reservation.passwordHash())
            .crtDt(now)
            .mdfcnDt(now)
            .build());

        List<TermsAgreement> agreements = new ArrayList<>();
        for (Map.Entry<TermsCode, String> entry : agreedTerms.agreedTerms().entrySet()) {
            agreements.add(TermsAgreement.builder()
                .mbrSn(savedMember.getSn())
                .trmsCd(entry.getKey())
                .trmsVer(entry.getValue())
                .agreYn(true)
                .agreDt(agreedTerms.agreedAt())
                .crtDt(now)
                .build());
        }
        termsAgreementRepository.saveAllAndFlush(agreements);

        identityVerificationRepository.saveAndFlush(IdentityVerification.builder()
            .mbrSn(savedMember.getSn())
            .prpsCd(IdentityVerificationPurpose.SIGNUP)
            .offrCd(PROVIDER_PORTONE)
            .offrDlngId(verified.identityVerificationId())
            .rsltCd(RESULT_SUCCESS)
            .idntyDt(verified.verifiedAt())
            .crtDt(now)
            .build());

        return new ConfirmedSignup(savedMember.getSn(), savedMember.getCrtDt(), null);
    }

    /**
     * 동시 요청으로 유일 제약 위반(DataIntegrityViolationException) 롤백 후 별도 읽기 트랜잭션에서 충돌 원인을 재판정한다.
     */
    @Transactional(readOnly = true)
    public ConfirmedSignup resolveConflictAfterIntegrityViolation(
        String ciHash,
        String phoneHash,
        String loginId,
        Instant now,
        Duration pendingExpiration
    ) {
        Instant pendingCutoff = now.minus(pendingExpiration);
        Optional<Member> existingByCi = memberRepository.findByCiHash(ciHash);
        if (existingByCi.isPresent()) {
            Member existing = existingByCi.get();
            if (existing.getSttsCd() == MemberStatus.PENDING && !existing.isPendingExpired(pendingCutoff)) {
                String resumeLoginId = memberCredentialRepository
                    .findByMbrSnAndCertTypeCd(existing.getSn(), CredentialType.LOCAL)
                    .map(MemberCredential::getLgnId)
                    .orElseThrow(() -> new BusinessException(UserErrorCode.DUPLICATE_IDENTITY));
                return new ConfirmedSignup(existing.getSn(), existing.getCrtDt(), resumeLoginId);
            }
            throw duplicateIdentityException(existing);
        }
        if (memberCredentialRepository.findByLgnId(loginId).isPresent()) {
            throw new BusinessException(UserErrorCode.LOGIN_ID_TAKEN);
        }
        Optional<Member> existingByPhone = memberRepository.findByTelnoHash(phoneHash);
        if (existingByPhone.isPresent()) {
            throw new BusinessException(UserErrorCode.DUPLICATE_IDENTITY);
        }
        throw new BusinessException(UserErrorCode.DUPLICATE_IDENTITY);
    }

    private void expirePendingOrThrowDuplicate(
        Long memberSn,
        Instant pendingCutoff,
        Instant now,
        boolean exposeMaskedLoginId
    ) {
        int updated = memberRepository.expirePendingIfEligible(memberSn, pendingCutoff, now);
        if (updated == 0) {
            // MariaDB REPEATABLE READ 스냅샷 오판을 막기 위해 Current Read로 최신 상태를 확인한다.
            Member reloaded = memberRepository.findByIdForUpdate(memberSn).orElse(null);
            if (reloaded == null || reloaded.getSttsCd() == MemberStatus.EXPIRED) {
                return;
            }
            if (!exposeMaskedLoginId) {
                throw new BusinessException(UserErrorCode.DUPLICATE_IDENTITY);
            }
            throw duplicateIdentityException(reloaded);
        }
        memberCredentialRepository.deleteByMbrSn(memberSn);
        memberCredentialRepository.flush();
    }

    private BusinessException duplicateIdentityException(Member existing) {
        if (existing.getSttsCd() == MemberStatus.ACTIVE
            || existing.getSttsCd() == MemberStatus.SUSPENDED
            || existing.getSttsCd() == MemberStatus.WITHDRAWN) {
            Optional<String> masked = memberCredentialRepository
                .findByMbrSnAndCertTypeCd(existing.getSn(), CredentialType.LOCAL)
                .map(MemberCredential::getLgnId)
                .map(PersonalInfoMasker::maskLoginId)
                .filter(s -> !s.isBlank());
            if (masked.isPresent()) {
                return new BusinessException(
                    UserErrorCode.DUPLICATE_IDENTITY,
                    Map.of("maskedLoginId", masked.get())
                );
            }
        }
        return new BusinessException(UserErrorCode.DUPLICATE_IDENTITY);
    }

    public record ConfirmedSignup(
        Long memberSn,
        Instant memberCreatedAt,
        String resumeLoginId
    ) {
    }
}
