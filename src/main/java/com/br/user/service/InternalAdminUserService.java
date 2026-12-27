package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.AdminUserDetailItem;
import com.br.user.dto.AdminUserDetailResponse;
import com.br.user.dto.AdminUserSearchResponse;
import com.br.user.dto.AdminUserStatsResponse;
import com.br.user.dto.AdminUserSummaryItem;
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
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 관리자 전용 내부 회원 조회(INT-USR-06) 및 가입 회원 수 통계(INT-USR-07) 서비스 (WBS 3.2.6.4).
 *
 * <p>보안 원칙:
 * <ul>
 *   <li>모든 개인정보(로그인 아이디·실명·휴대폰 번호)는 마스킹된 값만 반환하며 비밀번호·PIN 해시·CI·토큰은 절대 노출하지 않는다.</li>
 *   <li>7일이 경과한 PENDING 회원은 읽기 시점에 EXPIRED로 판정해 개인정보 복호화를 생략하고
 *       signupStep·pendingExpiresAt을 null로 반환한다.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class InternalAdminUserService {

    private static final Duration PENDING_EXPIRATION = Duration.ofDays(7);
    private static final int PIN_LOCK_THRESHOLD = 5;
    private static final Pattern POSITIVE_INTEGER_PATTERN = Pattern.compile("^[1-9][0-9]*$");
    private static final List<MemberStatus> REGISTERED_MEMBER_STATUSES = List.of(
        MemberStatus.ACTIVE,
        MemberStatus.SUSPENDED
    );

    private final MemberRepository memberRepository;
    private final MemberCredentialRepository memberCredentialRepository;
    private final MemberBankAccountRepository memberBankAccountRepository;
    private final PiiCryptoService piiCryptoService;
    private final Clock clock;

    /**
     * INT-USR-06 / F-ADM-03 관리자 회원 검색 (아이디 또는 회원번호 정확 일치, 0건 또는 1건).
     */
    public AdminUserSearchResponse searchUsers(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
        String query = rawQuery.strip();
        Optional<Member> found = findExactMemberByQuery(query);
        if (found.isEmpty()) {
            return new AdminUserSearchResponse(List.of());
        }
        Instant now = Instant.now(clock);
        return new AdminUserSearchResponse(List.of(toSummaryItem(found.get(), now)));
    }

    /**
     * INT-USR-06 / F-ADM-03 관리자 회원 상세 조회 (미존재 시 404 MEMBER_NOT_FOUND).
     */
    public AdminUserDetailResponse getUserDetail(Long userId) {
        if (userId == null || userId <= 0) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
        Member member = memberRepository.findById(userId)
            .orElseThrow(() -> new BusinessException(UserErrorCode.MEMBER_NOT_FOUND));
        Instant now = Instant.now(clock);
        return new AdminUserDetailResponse(toDetailItem(member, now));
    }

    /**
     * INT-USR-07 / F-ADM-02 가입 회원 수 집계 (ACTIVE · SUSPENDED, PENDING·EXPIRED·WITHDRAWN 제외).
     */
    public AdminUserStatsResponse getUserStats() {
        long members = memberRepository.countBySttsCdIn(REGISTERED_MEMBER_STATUSES);
        return new AdminUserStatsResponse(members);
    }

    private Optional<Member> findExactMemberByQuery(String query) {
        if (POSITIVE_INTEGER_PATTERN.matcher(query).matches()) {
            Optional<Long> parsedId = tryParseLong(query);
            if (parsedId.isPresent()) {
                Optional<Member> byId = memberRepository.findById(parsedId.get());
                if (byId.isPresent()) {
                    return byId;
                }
            }
        }
        String normalizedLoginId = query.toLowerCase(Locale.ROOT);
        return memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, normalizedLoginId)
            .filter(cred -> cred.getLgnId() != null
                && cred.getLgnId().toLowerCase(Locale.ROOT).equals(normalizedLoginId))
            .flatMap(cred -> memberRepository.findById(cred.getMbrSn()));
    }

    private AdminUserSummaryItem toSummaryItem(Member member, Instant now) {
        MemberStatus effectiveStatus = resolveEffectiveStatus(member, now);
        MaskedProfile profile = buildMaskedProfile(member, effectiveStatus);
        return new AdminUserSummaryItem(
            member.getSn(),
            profile.loginIdMasked(),
            profile.nameMasked(),
            profile.phoneMasked(),
            effectiveStatus.name(),
            profile.identityVerified(),
            profile.primaryAccountSet(),
            member.getCrtDt()
        );
    }

    private AdminUserDetailItem toDetailItem(Member member, Instant now) {
        MemberStatus effectiveStatus = resolveEffectiveStatus(member, now);
        MaskedProfile profile = buildMaskedProfile(member, effectiveStatus);
        boolean pinLocked = effectiveStatus != MemberStatus.EXPIRED
            && (member.getPinLckDt() != null || member.getPinFailCnt() >= PIN_LOCK_THRESHOLD);
        String signupStep = effectiveStatus == MemberStatus.PENDING ? "ACCOUNT" : null;
        Instant pendingExpiresAt = effectiveStatus == MemberStatus.PENDING && member.getCrtDt() != null
            ? member.getCrtDt().plus(PENDING_EXPIRATION)
            : null;

        return new AdminUserDetailItem(
            member.getSn(),
            profile.loginIdMasked(),
            profile.nameMasked(),
            profile.phoneMasked(),
            effectiveStatus.name(),
            profile.identityVerified(),
            profile.primaryAccountSet(),
            pinLocked,
            signupStep,
            pendingExpiresAt,
            member.getCrtDt()
        );
    }

    private MaskedProfile buildMaskedProfile(Member member, MemberStatus effectiveStatus) {
        if (effectiveStatus == MemberStatus.EXPIRED) {
            return new MaskedProfile(null, null, null, false, false);
        }

        String loginIdMasked = memberCredentialRepository
            .findByMbrSnAndCertTypeCd(member.getSn(), CredentialType.LOCAL)
            .map(MemberCredential::getLgnId)
            .filter(id -> !id.isBlank())
            .map(PersonalInfoMasker::maskLoginId)
            .orElse(null);

        String nameMasked = PersonalInfoMasker.maskName(member.getRlnm());

        String phoneMasked = null;
        if (member.getTelnoEnc() != null) {
            String plainPhone = piiCryptoService.decryptPhone(member.getTelnoEnc());
            String masked = PersonalInfoMasker.maskPhone(plainPhone);
            phoneMasked = masked.isBlank() ? null : masked;
        }

        boolean identityVerified = member.getCiHash() != null && !member.getCiHash().isBlank();
        boolean primaryAccountSet = memberBankAccountRepository.existsByMbrSnAndRprsYnTrueAndSttsCd(
            member.getSn(), MemberBankAccountStatus.ACTIVE
        );
        return new MaskedProfile(loginIdMasked, nameMasked, phoneMasked, identityVerified, primaryAccountSet);
    }

    private static MemberStatus resolveEffectiveStatus(Member member, Instant now) {
        if (member.isPendingExpired(now.minus(PENDING_EXPIRATION))) {
            return MemberStatus.EXPIRED;
        }
        return member.getSttsCd();
    }

    private static Optional<Long> tryParseLong(String value) {
        try {
            return Optional.of(Long.parseLong(value));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private record MaskedProfile(
        String loginIdMasked,
        String nameMasked,
        String phoneMasked,
        boolean identityVerified,
        boolean primaryAccountSet
    ) {
    }
}
