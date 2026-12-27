package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.AdminUserDetailResponse;
import com.br.user.dto.AdminUserSearchResponse;
import com.br.user.dto.AdminUserStatsResponse;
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
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("WBS 3.2.6.4 관리자 회원 조회(INT-USR-06) 및 통계(INT-USR-07) 서비스 단위 테스트")
class InternalAdminUserServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-26T09:00:00Z");

    @Mock
    private MemberRepository memberRepository;
    @Mock
    private MemberCredentialRepository memberCredentialRepository;
    @Mock
    private MemberBankAccountRepository memberBankAccountRepository;
    @Mock
    private PiiCryptoService piiCryptoService;

    private InternalAdminUserService service;

    @BeforeEach
    void setUp() {
        service = new InternalAdminUserService(
            memberRepository,
            memberCredentialRepository,
            memberBankAccountRepository,
            piiCryptoService,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void 회원번호_정확_일치로_ACTIVE_회원을_마스킹하여_반환한다() {
        Member active = buildMember(42L, MemberStatus.ACTIVE, NOW.minus(Duration.ofDays(3)));
        MemberCredential local = MemberCredential.builder()
            .mbrSn(42L).certTypeCd(CredentialType.LOCAL).lgnId("baro2026").pswdHash("$2a$pw").build();

        when(memberRepository.findById(42L)).thenReturn(Optional.of(active));
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(42L, CredentialType.LOCAL))
            .thenReturn(Optional.of(local));
        when(piiCryptoService.decryptPhone(any())).thenReturn("01012345678");
        when(memberBankAccountRepository.existsByMbrSnAndRprsYnTrueAndSttsCd(42L, MemberBankAccountStatus.ACTIVE))
            .thenReturn(true);

        AdminUserSearchResponse res = service.searchUsers(" 42 ");

        assertThat(res.items()).hasSize(1);
        var item = res.items().get(0);
        assertThat(item.userId()).isEqualTo(42L);
        assertThat(item.loginIdMasked()).isEqualTo("ba******");
        assertThat(item.nameMasked()).isEqualTo("홍*동");
        assertThat(item.phoneMasked()).isEqualTo("010-****-5678");
        assertThat(item.status()).isEqualTo("ACTIVE");
        assertThat(item.identityVerified()).isTrue();
        assertThat(item.primaryAccountSet()).isTrue();
        assertThat(item.toString()).doesNotContain("홍*동").doesNotContain("ba******").doesNotContain("010-****-5678");
    }

    @Test
    void 로그인_아이디는_대소문자_구분없이_소문자로_정규화해_정확_일치로_조회한다() {
        Member active = buildMember(15L, MemberStatus.ACTIVE, NOW.minus(Duration.ofDays(1)));
        MemberCredential local = MemberCredential.builder()
            .mbrSn(15L).certTypeCd(CredentialType.LOCAL).lgnId("baroUser").pswdHash("$2a$pw").build();

        when(memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, "barouser"))
            .thenReturn(Optional.of(local));
        when(memberRepository.findById(15L)).thenReturn(Optional.of(active));
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(15L, CredentialType.LOCAL))
            .thenReturn(Optional.of(local));
        when(piiCryptoService.decryptPhone(any())).thenReturn("01099998888");
        when(memberBankAccountRepository.existsByMbrSnAndRprsYnTrueAndSttsCd(15L, MemberBankAccountStatus.ACTIVE))
            .thenReturn(false);

        AdminUserSearchResponse res = service.searchUsers("  BaroUser  ");

        assertThat(res.items()).hasSize(1);
        assertThat(res.items().get(0).userId()).isEqualTo(15L);
    }

    @Test
    void Long_범위_초과_숫자_검색어도_예외없이_아이디_검색으로_안전_폴백한다() {
        String hugeDigits = "99999999999999999999999999";
        when(memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, hugeDigits))
            .thenReturn(Optional.empty());

        AdminUserSearchResponse res = service.searchUsers(hugeDigits);

        assertThat(res.items()).isEmpty();
    }

    @Test
    void 빈_검색어는_400_VALIDATION_FAILED로_거절한다() {
        assertThatThrownBy(() -> service.searchUsers("   "))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.VALIDATION_FAILED);
    }

    @Test
    void 상세_조회_유효_PENDING_회원은_signupStep과_pendingExpiresAt을_반환한다() {
        Instant createdAt = NOW.minus(Duration.ofDays(2));
        Member pending = buildMember(20L, MemberStatus.PENDING, createdAt);

        when(memberRepository.findById(20L)).thenReturn(Optional.of(pending));
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(20L, CredentialType.LOCAL))
            .thenReturn(Optional.empty());
        when(piiCryptoService.decryptPhone(any())).thenReturn("01011112222");
        when(memberBankAccountRepository.existsByMbrSnAndRprsYnTrueAndSttsCd(20L, MemberBankAccountStatus.ACTIVE))
            .thenReturn(false);

        AdminUserDetailResponse res = service.getUserDetail(20L);

        assertThat(res.member().status()).isEqualTo("PENDING");
        assertThat(res.member().signupStep()).isEqualTo("ACCOUNT");
        assertThat(res.member().pendingExpiresAt()).isEqualTo(createdAt.plus(Duration.ofDays(7)));
        assertThat(res.member().identityVerified()).isTrue();
        assertThat(res.member().pinLocked()).isFalse();
    }

    @Test
    void 상세_조회_7일_경과_PENDING은_EXPIRED로_판정하고_개인정보_복호화를_생략한다() {
        Member expiredPending = buildMember(21L, MemberStatus.PENDING, NOW.minus(Duration.ofDays(7)));
        when(memberRepository.findById(21L)).thenReturn(Optional.of(expiredPending));

        AdminUserDetailResponse res = service.getUserDetail(21L);

        assertThat(res.member().status()).isEqualTo("EXPIRED");
        assertThat(res.member().loginIdMasked()).isNull();
        assertThat(res.member().nameMasked()).isNull();
        assertThat(res.member().phoneMasked()).isNull();
        assertThat(res.member().identityVerified()).isFalse();
        assertThat(res.member().primaryAccountSet()).isFalse();
        assertThat(res.member().signupStep()).isNull();
        assertThat(res.member().pendingExpiresAt()).isNull();
        verifyNoInteractions(piiCryptoService, memberBankAccountRepository);
    }

    @Test
    void 상세_조회_미존재_회원은_404_MEMBER_NOT_FOUND를_반환한다() {
        when(memberRepository.findById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getUserDetail(999L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(UserErrorCode.MEMBER_NOT_FOUND);
    }

    @Test
    void INT_USR_07_통계는_ACTIVE와_SUSPENDED_회원수를_집계한다() {
        when(memberRepository.countBySttsCdIn(List.of(MemberStatus.ACTIVE, MemberStatus.SUSPENDED)))
            .thenReturn(128L);

        AdminUserStatsResponse res = service.getUserStats();

        assertThat(res.members()).isEqualTo(128L);
    }

    @Test
    void DB_콜레이션이_악센트를_무시해도_소문자_정규화_정확일치가_아니면_검색에서_제외한다() {
        MemberCredential local = MemberCredential.builder()
            .mbrSn(15L).certTypeCd(CredentialType.LOCAL).lgnId("baro2026").pswdHash("$2a$pw").build();

        when(memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, "báro2026"))
            .thenReturn(Optional.of(local));

        AdminUserSearchResponse res = service.searchUsers("báro2026");

        assertThat(res.items()).isEmpty();
    }

    @Test
    void 상세_조회_PIN_잠금_경계값은_실패횟수_4회는_미잠금_5회는_잠금으로_판정한다() {
        Member fourFails = buildMember(30L, MemberStatus.ACTIVE, NOW.minus(Duration.ofDays(1)));
        ReflectionTestUtils.setField(fourFails, "pinFailCnt", 4);
        Member fiveFails = buildMember(31L, MemberStatus.ACTIVE, NOW.minus(Duration.ofDays(1)));
        ReflectionTestUtils.setField(fiveFails, "pinFailCnt", 5);

        when(memberRepository.findById(30L)).thenReturn(Optional.of(fourFails));
        when(memberRepository.findById(31L)).thenReturn(Optional.of(fiveFails));
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(30L, CredentialType.LOCAL)).thenReturn(Optional.empty());
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(31L, CredentialType.LOCAL)).thenReturn(Optional.empty());
        when(piiCryptoService.decryptPhone(any())).thenReturn("01012345678");
        when(memberBankAccountRepository.existsByMbrSnAndRprsYnTrueAndSttsCd(30L, MemberBankAccountStatus.ACTIVE))
            .thenReturn(false);
        when(memberBankAccountRepository.existsByMbrSnAndRprsYnTrueAndSttsCd(31L, MemberBankAccountStatus.ACTIVE))
            .thenReturn(false);

        assertThat(service.getUserDetail(30L).member().pinLocked()).isFalse();
        assertThat(service.getUserDetail(31L).member().pinLocked()).isTrue();
    }

    private static Member buildMember(Long sn, MemberStatus status, Instant crtDt) {
        Member member = Member.builder()
            .rlnm("홍길동")
            .brdt(LocalDate.of(1999, 4, 15))
            .telnoEnc(new byte[]{1, 2, 3})
            .telnoHash("tel-hash-" + sn)
            .ciHash("ci-hash-" + sn)
            .sttsCd(status)
            .crtDt(crtDt)
            .build();
        ReflectionTestUtils.setField(member, "sn", sn);
        return member;
    }
}
