package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.InternalUserLookupResponse;
import com.br.user.dto.InternalUserSummaryResponse;
import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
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
 * 내부 서비스 간 회원 조회(INT-USR-01 · INT-USR-02) 읽기 전용 서비스 (WBS 3.2.6.1).
 *
 * <p>보안·정합성 원칙:
 * <ul>
 *   <li>회원 조회 → 실효 상태 판정(7일 경과 PENDING → EXPIRED) → 개인정보 제공 가능 여부 확인 →
 *       필요 시에만 복호화 → DTO 생성 순서를 따른다.</li>
 *   <li>탈퇴(WITHDRAWN)·만료(EXPIRED) 회원은 DB 잔존 여부와 무관하게 개인정보 복호화를 생략하고
 *       null(및 불리언 false)로 응답해 만료·탈퇴 개인정보 노출을 차단한다.</li>
 *   <li>실명·휴대폰·아이디 원문은 로그에 남기지 않는다.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class InternalUserQueryService {

    /** 가입 대기(PENDING) 회원 만료 기한: 생성 후 7일 (SignupService·LoginSessionService와 동일 기준). */
    private static final Duration PENDING_EXPIRATION = Duration.ofDays(7);

    /** tb_mbr_crdnl_m.lgn_id 최대 길이. */
    private static final int MAX_LOGIN_ID_LENGTH = 50;

    private final MemberRepository memberRepository;
    private final MemberCredentialRepository memberCredentialRepository;
    private final MemberBankAccountRepository memberBankAccountRepository;
    private final PiiCryptoService piiCryptoService;
    private final Clock clock;

    /**
     * INT-USR-01 / F-CTR-03·06·17 당사자 정보 및 가입 단계 요약 조회.
     *
     * <p>유효한 PENDING 회원도 실명({@code name})을 반환해 trade-service가 모의 오픈뱅킹 계좌 짝을
     * 찾을 수 있게 한다. 7일 경과 PENDING은 읽기 시점에 {@code EXPIRED}로 판정하며 DB는 변경하지 않는다.
     */
    public InternalUserSummaryResponse getUserSummary(long userId) {
        if (userId <= 0) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }

        Member member = memberRepository.findById(userId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND));

        MemberStatus effectiveStatus = resolveEffectiveStatus(member);
        if (effectiveStatus == MemberStatus.WITHDRAWN || effectiveStatus == MemberStatus.EXPIRED) {
            return new InternalUserSummaryResponse(
                null,
                null,
                null,
                null,
                effectiveStatus,
                false,
                false
            );
        }

        String decryptedPhone = decryptPhoneIfPresent(member.getTelnoEnc());
        String phoneMasked = decryptedPhone != null ? PersonalInfoMasker.maskPhone(decryptedPhone) : null;
        String loginId = memberCredentialRepository
            .findByMbrSnAndCertTypeCd(member.getSn(), CredentialType.LOCAL)
            .map(MemberCredential::getLgnId)
            .orElse(null);
        boolean primaryAccountSet = memberBankAccountRepository
            .existsByMbrSnAndRprsYnTrueAndSttsCd(member.getSn(), MemberBankAccountStatus.ACTIVE);
        boolean pinSet = member.getPinHash() != null && !member.getPinHash().isBlank();

        return new InternalUserSummaryResponse(
            member.getRlnm(),
            member.getBrdt(),
            phoneMasked,
            loginId,
            effectiveStatus,
            primaryAccountSet,
            pinSet
        );
    }

    /**
     * INT-USR-02 / F-CTR-07 로그인 아이디로 초대 대상 회원 조회.
     *
     * <p>존재하지 않거나 만료된(EXPIRED, 7일 경과 PENDING) 계정은 아이디 점유 해제 대상이므로
     * 404 {@code NOT_FOUND}를 반환한다. 탈퇴(WITHDRAWN) 회원은 개인정보를 비워 반환한다.
     */
    public InternalUserLookupResponse findUserByLoginId(String rawLoginId) {
        if (rawLoginId == null || rawLoginId.isBlank()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
        String normalizedLoginId = rawLoginId.strip();
        if (normalizedLoginId.length() > MAX_LOGIN_ID_LENGTH) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }

        MemberCredential credential = memberCredentialRepository
            .findByCertTypeCdAndLgnId(CredentialType.LOCAL, normalizedLoginId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND));

        Member member = memberRepository.findById(credential.getMbrSn())
            .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND));

        MemberStatus effectiveStatus = resolveEffectiveStatus(member);
        if (effectiveStatus == MemberStatus.EXPIRED) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND);
        }
        if (effectiveStatus == MemberStatus.WITHDRAWN) {
            return new InternalUserLookupResponse(
                member.getSn(),
                null,
                null,
                MemberStatus.WITHDRAWN
            );
        }

        String decryptedPhone = decryptPhoneIfPresent(member.getTelnoEnc());
        String phoneLast4 = decryptedPhone != null ? PersonalInfoMasker.extractPhoneLast4(decryptedPhone) : null;

        return new InternalUserLookupResponse(
            member.getSn(),
            PersonalInfoMasker.maskName(member.getRlnm()),
            phoneLast4,
            effectiveStatus
        );
    }

    private MemberStatus resolveEffectiveStatus(Member member) {
        Instant pendingCutoff = Instant.now(clock).minus(PENDING_EXPIRATION);
        return member.isPendingExpired(pendingCutoff) ? MemberStatus.EXPIRED : member.getSttsCd();
    }

    /**
     * 저장된 휴대폰 암호문을 복호화하고 저장 형식(숫자 10~11자리)을 검증한다.
     * 저장 데이터 손상·암호키 불일치·비정상 평문은 400으로 오인되지 않도록
     * {@link IllegalStateException}(500)으로 명확히 전파한다.
     */
    private String decryptPhoneIfPresent(byte[] telnoEnc) {
        if (telnoEnc == null) {
            return null;
        }
        final String decrypted;
        try {
            decrypted = piiCryptoService.decryptPhone(telnoEnc);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("저장된 휴대폰 번호 암호문 형식이 올바르지 않습니다.", e);
        }
        String digits = decrypted != null ? decrypted.replaceAll("[^0-9]", "") : "";
        if (digits.length() < 10 || digits.length() > 11) {
            throw new IllegalStateException("복호화된 휴대폰 번호 형식이 올바르지 않습니다.");
        }
        return digits;
    }
}
