package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.InternalTransferAccountResponse;
import com.br.user.dto.InternalUserLookupResponse;
import com.br.user.dto.InternalUserPhoneResponse;
import com.br.user.dto.InternalUserSummaryResponse;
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
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("내부 회원 조회 서비스 단위 테스트")
class InternalUserQueryServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T06:00:00Z");
    private static final byte[] ENC_PHONE = new byte[] {1, 2, 3, 4};

    @Mock
    private MemberRepository memberRepository;
    @Mock
    private MemberCredentialRepository memberCredentialRepository;
    @Mock
    private MemberBankAccountRepository memberBankAccountRepository;
    @Mock
    private PiiCryptoService piiCryptoService;

    private InternalUserQueryService service;

    @BeforeEach
    void setUp() {
        service = new InternalUserQueryService(
            memberRepository,
            memberCredentialRepository,
            memberBankAccountRepository,
            piiCryptoService,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    // ==================== INT-USR-01 ====================

    @Test
    void ACTIVE_회원_요약은_실명_생년월일_마스킹번호_아이디_주계좌_PIN_설정을_반환한다() {
        Member member = createMember(10L, "홍길동", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.ACTIVE, "$2a$pin", NOW.minus(Duration.ofDays(10)));
        MemberCredential cred = createLocalCredential(10L, "baro2026");
        when(memberRepository.findById(10L)).thenReturn(Optional.of(member));
        when(piiCryptoService.decryptPhone(ENC_PHONE)).thenReturn("01012345678");
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(10L, CredentialType.LOCAL)).thenReturn(Optional.of(cred));
        when(memberBankAccountRepository.existsByMbrSnAndRprsYnTrueAndSttsCd(10L, MemberBankAccountStatus.ACTIVE)).thenReturn(true);

        InternalUserSummaryResponse response = service.getUserSummary(10L);

        assertThat(response.name()).isEqualTo("홍길동");
        assertThat(response.birthDate()).isEqualTo(LocalDate.of(1995, 5, 10));
        assertThat(response.phoneMasked()).isEqualTo("010-****-5678");
        assertThat(response.loginId()).isEqualTo("baro2026");
        assertThat(response.status()).isEqualTo(MemberStatus.ACTIVE);
        assertThat(response.primaryAccountSet()).isTrue();
        assertThat(response.pinSet()).isTrue();
        assertThat(response.toString()).doesNotContain("홍길동", "010-****-5678", "baro2026");
    }

    @Test
    void 유효한_PENDING_회원도_실명과_가입단계를_반환한다() {
        Member pending = createMember(11L, "김바로", LocalDate.of(1998, 3, 20), ENC_PHONE, MemberStatus.PENDING, null, NOW.minus(Duration.ofDays(3)));
        MemberCredential cred = createLocalCredential(11L, "pending01");
        when(memberRepository.findById(11L)).thenReturn(Optional.of(pending));
        when(piiCryptoService.decryptPhone(ENC_PHONE)).thenReturn("01099990011");
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(11L, CredentialType.LOCAL)).thenReturn(Optional.of(cred));
        when(memberBankAccountRepository.existsByMbrSnAndRprsYnTrueAndSttsCd(11L, MemberBankAccountStatus.ACTIVE)).thenReturn(false);

        InternalUserSummaryResponse response = service.getUserSummary(11L);

        assertThat(response.name()).isEqualTo("김바로");
        assertThat(response.status()).isEqualTo(MemberStatus.PENDING);
        assertThat(response.primaryAccountSet()).isFalse();
        assertThat(response.pinSet()).isFalse();
    }

    @Test
    void 정확히_7일이_지난_PENDING_회원은_복호화_없이_EXPIRED와_null로_반환한다() {
        Member expiredPending = createMember(12L, "홍길동", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.PENDING, null, NOW.minus(Duration.ofDays(7)));
        when(memberRepository.findById(12L)).thenReturn(Optional.of(expiredPending));

        InternalUserSummaryResponse response = service.getUserSummary(12L);

        assertThat(response.status()).isEqualTo(MemberStatus.EXPIRED);
        assertThat(response.name()).isNull();
        assertThat(response.birthDate()).isNull();
        assertThat(response.phoneMasked()).isNull();
        assertThat(response.loginId()).isNull();
        assertThat(response.primaryAccountSet()).isFalse();
        assertThat(response.pinSet()).isFalse();
        verifyNoInteractions(piiCryptoService, memberCredentialRepository, memberBankAccountRepository);
    }

    @Test
    void 탈퇴_회원은_복호화_없이_WITHDRAWN과_개인정보_null로_반환한다() {
        Member withdrawn = createMember(13L, "홍길동", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.WITHDRAWN, "$2a$pin", NOW.minus(Duration.ofDays(30)));
        when(memberRepository.findById(13L)).thenReturn(Optional.of(withdrawn));

        InternalUserSummaryResponse response = service.getUserSummary(13L);

        assertThat(response.status()).isEqualTo(MemberStatus.WITHDRAWN);
        assertThat(response.name()).isNull();
        assertThat(response.primaryAccountSet()).isFalse();
        assertThat(response.pinSet()).isFalse();
        verifyNoInteractions(piiCryptoService, memberCredentialRepository, memberBankAccountRepository);
    }

    @Test
    void userId가_0_이하면_400_미존재면_404를_반환한다() {
        assertThatThrownBy(() -> service.getUserSummary(0L))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.VALIDATION_FAILED);

        when(memberRepository.findById(999L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getUserSummary(999L))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.NOT_FOUND);
    }

    @Test
    void 저장된_휴대폰_암호문이_손상되었으면_500_IllegalStateException으로_전파한다() {
        Member member = createMember(14L, "홍길동", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.ACTIVE, "$2a$pin", NOW.minus(Duration.ofDays(1)));
        when(memberRepository.findById(14L)).thenReturn(Optional.of(member));
        when(piiCryptoService.decryptPhone(ENC_PHONE)).thenThrow(new IllegalArgumentException("손상된 암호문"));

        assertThatThrownBy(() -> service.getUserSummary(14L))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 복호화된_휴대폰_번호가_순수_숫자_10_11자리가_아니면_500_IllegalStateException을_던진다() {
        Member member = createMember(15L, "홍길동", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.ACTIVE, "$2a$pin", NOW.minus(Duration.ofDays(1)));
        when(memberRepository.findById(15L)).thenReturn(Optional.of(member));
        when(piiCryptoService.decryptPhone(ENC_PHONE)).thenReturn("1234", "010abc12345678");

        assertThatThrownBy(() -> service.getUserSummary(15L))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.getUserSummary(15L))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 만료_직전_1ms인_PENDING_회원은_유효한_PENDING으로_실명을_반환한다() {
        Member almostExpired = createMember(
            16L, "이바로", LocalDate.of(1996, 1, 1), ENC_PHONE, MemberStatus.PENDING, null,
            NOW.minus(Duration.ofDays(7)).plusMillis(1)
        );
        when(memberRepository.findById(16L)).thenReturn(Optional.of(almostExpired));
        when(piiCryptoService.decryptPhone(ENC_PHONE)).thenReturn("01012345678");
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(16L, CredentialType.LOCAL)).thenReturn(Optional.empty());
        when(memberBankAccountRepository.existsByMbrSnAndRprsYnTrueAndSttsCd(16L, MemberBankAccountStatus.ACTIVE)).thenReturn(false);

        InternalUserSummaryResponse response = service.getUserSummary(16L);

        assertThat(response.status()).isEqualTo(MemberStatus.PENDING);
        assertThat(response.name()).isEqualTo("이바로");
        assertThat(response.loginId()).isNull();
    }

    @Test
    void DB에_이미_EXPIRED로_저장된_회원은_요약에서_복호화_없이_null로_반환한다() {
        Member expired = createMember(17L, "홍길동", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.EXPIRED, null, NOW.minus(Duration.ofDays(30)));
        when(memberRepository.findById(17L)).thenReturn(Optional.of(expired));

        InternalUserSummaryResponse response = service.getUserSummary(17L);

        assertThat(response.status()).isEqualTo(MemberStatus.EXPIRED);
        assertThat(response.name()).isNull();
        verifyNoInteractions(piiCryptoService, memberCredentialRepository, memberBankAccountRepository);
    }

    // ==================== INT-USR-02 ====================

    @Test
    void 로그인_아이디로_ACTIVE_회원을_조회하면_마스킹_실명과_휴대폰_뒤_4자리를_반환한다() {
        MemberCredential cred = createLocalCredential(20L, "baro2026");
        Member member = createMember(20L, "홍길동", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.ACTIVE, "$2a$pin", NOW.minus(Duration.ofDays(5)));
        when(memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, "baro2026")).thenReturn(Optional.of(cred));
        when(memberRepository.findById(20L)).thenReturn(Optional.of(member));
        when(piiCryptoService.decryptPhone(ENC_PHONE)).thenReturn("01012340078");

        InternalUserLookupResponse response = service.findUserByLoginId(" baro2026 ");

        assertThat(response.userId()).isEqualTo(20L);
        assertThat(response.nameMasked()).isEqualTo("홍*동");
        assertThat(response.phoneLast4()).isEqualTo("0078");
        assertThat(response.status()).isEqualTo(MemberStatus.ACTIVE);
        assertThat(response.toString()).doesNotContain("홍*동", "0078");
    }

    @Test
    void 만료된_PENDING_또는_EXPIRED_계정은_아이디_조회에서_404_NOT_FOUND를_반환한다() {
        MemberCredential cred = createLocalCredential(21L, "expired01");
        Member expiredPending = createMember(21L, "홍길동", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.PENDING, null, NOW.minus(Duration.ofDays(7)));
        when(memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, "expired01")).thenReturn(Optional.of(cred));
        when(memberRepository.findById(21L)).thenReturn(Optional.of(expiredPending));

        assertThatThrownBy(() -> service.findUserByLoginId("expired01"))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.NOT_FOUND);
        verifyNoInteractions(piiCryptoService);
    }

    @Test
    void 탈퇴_회원은_아이디_조회에서_개인정보_없이_WITHDRAWN을_반환한다() {
        MemberCredential cred = createLocalCredential(22L, "left01");
        Member withdrawn = createMember(22L, "홍길동", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.WITHDRAWN, null, NOW.minus(Duration.ofDays(20)));
        when(memberCredentialRepository.findByCertTypeCdAndLgnId(CredentialType.LOCAL, "left01")).thenReturn(Optional.of(cred));
        when(memberRepository.findById(22L)).thenReturn(Optional.of(withdrawn));

        InternalUserLookupResponse response = service.findUserByLoginId("left01");

        assertThat(response.userId()).isEqualTo(22L);
        assertThat(response.nameMasked()).isNull();
        assertThat(response.phoneLast4()).isNull();
        assertThat(response.status()).isEqualTo(MemberStatus.WITHDRAWN);
        verifyNoInteractions(piiCryptoService);
    }

    @Test
    void 아이디가_공백이거나_50자를_초과하면_400_VALIDATION_FAILED를_반환한다() {
        assertThatThrownBy(() -> service.findUserByLoginId("   "))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.VALIDATION_FAILED);

        assertThatThrownBy(() -> service.findUserByLoginId("a".repeat(51)))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.VALIDATION_FAILED);
    }

    // ==================== INT-USR-05 ====================

    @Test
    void ACTIVE_회원의_송금용_주계좌_조회시_핀테크이용번호_은행코드_예금주를_반환하고_toString은_가린다() {
        Member active = createMember(30L, "홍길동", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.ACTIVE, "$2a$pin", NOW.minus(Duration.ofDays(5)));
        MemberBankAccount account = createBankAccount(30L, "123456789012345678901234", "088", "홍길동");
        when(memberRepository.findById(30L)).thenReturn(Optional.of(active));
        when(memberBankAccountRepository.findByMbrSnAndRprsYnTrueAndSttsCd(30L, MemberBankAccountStatus.ACTIVE))
            .thenReturn(Optional.of(account));

        InternalTransferAccountResponse response = service.getTransferAccount(30L);

        assertThat(response.fintechUseNum()).isEqualTo("123456789012345678901234");
        assertThat(response.bankCode()).isEqualTo("088");
        assertThat(response.holderName()).isEqualTo("홍길동");
        assertThat(response.toString()).doesNotContain("123456789012345678901234", "088", "홍길동");
        verifyNoInteractions(piiCryptoService, memberCredentialRepository);
    }

    @Test
    void 송금용_주계좌_조회에서_PENDING_정지는_403_탈퇴_만료는_404로_계좌조회_없이_거절한다() {
        Member pending = createMember(31L, "김대기", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.PENDING, null, NOW.minus(Duration.ofDays(2)));
        Member suspended = createMember(32L, "김정지", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.SUSPENDED, "$2a$pin", NOW.minus(Duration.ofDays(10)));
        Member expiredPending = createMember(33L, "김만료", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.PENDING, null, NOW.minus(Duration.ofDays(7)));
        Member withdrawn = createMember(34L, "김탈퇴", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.WITHDRAWN, null, NOW.minus(Duration.ofDays(20)));
        when(memberRepository.findById(31L)).thenReturn(Optional.of(pending));
        when(memberRepository.findById(32L)).thenReturn(Optional.of(suspended));
        when(memberRepository.findById(33L)).thenReturn(Optional.of(expiredPending));
        when(memberRepository.findById(34L)).thenReturn(Optional.of(withdrawn));

        assertThatThrownBy(() -> service.getTransferAccount(31L))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(CommonErrorCode.FORBIDDEN);
        assertThatThrownBy(() -> service.getTransferAccount(32L))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(CommonErrorCode.FORBIDDEN);
        assertThatThrownBy(() -> service.getTransferAccount(33L))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(CommonErrorCode.NOT_FOUND);
        assertThatThrownBy(() -> service.getTransferAccount(34L))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(CommonErrorCode.NOT_FOUND);

        verifyNoInteractions(memberBankAccountRepository, piiCryptoService);
    }

    @Test
    void 송금용_주계좌_미존재는_404_핀테크번호_미발급은_409_형식오류는_500을_던진다() {
        Member active = createMember(35L, "홍길동", LocalDate.of(1995, 5, 10), ENC_PHONE, MemberStatus.ACTIVE, "$2a$pin", NOW.minus(Duration.ofDays(5)));
        when(memberRepository.findById(35L)).thenReturn(Optional.of(active));

        // 1) 활성 대표계좌 미존재 → 404
        when(memberBankAccountRepository.findByMbrSnAndRprsYnTrueAndSttsCd(35L, MemberBankAccountStatus.ACTIVE))
            .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getTransferAccount(35L))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(CommonErrorCode.NOT_FOUND);

        // 2) 핀테크이용번호 null(미발급) → 409 INVALID_STATE
        when(memberBankAccountRepository.findByMbrSnAndRprsYnTrueAndSttsCd(35L, MemberBankAccountStatus.ACTIVE))
            .thenReturn(Optional.of(createBankAccount(35L, null, "088", "홍길동")));
        assertThatThrownBy(() -> service.getTransferAccount(35L))
            .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(CommonErrorCode.INVALID_STATE);

        // 3) 핀테크이용번호 길이/형식 오류 → 500
        when(memberBankAccountRepository.findByMbrSnAndRprsYnTrueAndSttsCd(35L, MemberBankAccountStatus.ACTIVE))
            .thenReturn(Optional.of(createBankAccount(35L, "short-fintech", "088", "홍길동")));
        assertThatThrownBy(() -> service.getTransferAccount(35L))
            .isInstanceOf(IllegalStateException.class);

        // 4) 은행코드·예금주 비정상 → 500
        when(memberBankAccountRepository.findByMbrSnAndRprsYnTrueAndSttsCd(35L, MemberBankAccountStatus.ACTIVE))
            .thenReturn(Optional.of(createBankAccount(35L, "123456789012345678901234", "AB", "홍길동")));
        assertThatThrownBy(() -> service.getTransferAccount(35L))
            .isInstanceOf(IllegalStateException.class);

        when(memberBankAccountRepository.findByMbrSnAndRprsYnTrueAndSttsCd(35L, MemberBankAccountStatus.ACTIVE))
            .thenReturn(Optional.of(createBankAccount(35L, "123456789012345678901234", "088", "  ")));
        assertThatThrownBy(() -> service.getTransferAccount(35L))
            .isInstanceOf(IllegalStateException.class);
    }

    // ==================== INT-USR-08 ====================

    @ParameterizedTest
    @EnumSource(value = MemberStatus.class, names = {"ACTIVE", "PENDING", "SUSPENDED"})
    void 활성_만료직전_가입대기_정지_회원은_번호를_반환하고_문자열에서는_가린다(MemberStatus status) {
        givenPhoneMember(status, ENC_PHONE, NOW.minus(Duration.ofDays(7)).plusMillis(1));
        when(piiCryptoService.decryptPhone(ENC_PHONE)).thenReturn("01012345678");

        InternalUserPhoneResponse response = service.getUserPhone(7L);

        assertThat(response.phone()).isEqualTo("01012345678");
        assertThat(response.toString()).isEqualTo("InternalUserPhoneResponse[***]");
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void 휴대폰_조회시_회원번호가_양수가_아니면_조회_전에_거절한다(long userId) {
        assertThatThrownBy(() -> service.getUserPhone(userId))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode").isEqualTo(CommonErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(memberRepository, piiCryptoService);
    }

    @Test
    void 미존재_회원은_복호화_없이_MEMBER_NOT_FOUND로_거절한다() {
        when(memberRepository.findById(7L)).thenReturn(Optional.empty());

        assertPhoneMemberNotFound();
    }

    @ParameterizedTest
    @EnumSource(value = MemberStatus.class, names = {"WITHDRAWN", "EXPIRED", "PENDING"})
    void 탈퇴_만료_정확히_7일된_가입대기_회원은_복호화_없이_거절한다(MemberStatus status) {
        givenPhoneMember(status, ENC_PHONE, NOW.minus(Duration.ofDays(7)));

        assertPhoneMemberNotFound();
    }

    @Test
    void 휴대폰_암호문이_누락되면_서버_오류로_처리한다() {
        givenPhoneMember(MemberStatus.ACTIVE, null, NOW);

        assertThatThrownBy(() -> service.getUserPhone(7L))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("저장된 휴대폰 번호가 비어 있습니다.");
        verifyNoInteractions(piiCryptoService);
    }

    @Test
    void 휴대폰_암호문이_손상되면_서버_오류로_처리한다() {
        givenPhoneMember(MemberStatus.ACTIVE, ENC_PHONE, NOW);
        when(piiCryptoService.decryptPhone(ENC_PHONE)).thenThrow(new IllegalArgumentException());

        assertThatThrownBy(() -> service.getUserPhone(7L))
            .isInstanceOf(IllegalStateException.class)
            .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"010123456", "010123456789", "0101234567a"})
    void 복호화된_휴대폰_번호_형식이_잘못되면_서버_오류로_처리한다(String phone) {
        givenPhoneMember(MemberStatus.ACTIVE, ENC_PHONE, NOW);
        when(piiCryptoService.decryptPhone(ENC_PHONE)).thenReturn(phone);

        assertThatThrownBy(() -> service.getUserPhone(7L))
            .isInstanceOf(IllegalStateException.class);
    }

    private void givenPhoneMember(MemberStatus status, byte[] encryptedPhone, Instant createdAt) {
        Member member = createMember(7L, "가상회원", LocalDate.of(1995, 5, 10), encryptedPhone, status, null, createdAt);
        when(memberRepository.findById(7L)).thenReturn(Optional.of(member));
    }

    private void assertPhoneMemberNotFound() {
        assertThatThrownBy(() -> service.getUserPhone(7L))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode").isEqualTo(UserErrorCode.MEMBER_NOT_FOUND);
        verifyNoInteractions(piiCryptoService);
    }

    private MemberBankAccount createBankAccount(Long memberSn, String fintechUseNum, String bankCode, String holderName) {
        return MemberBankAccount.builder()
            .mbrSn(memberSn)
            .bankCd(bankCode)
            .bacntNoEnc(new byte[] {1, 2, 3})
            .bacntNoHash("h".repeat(64))
            .dpstrNm(holderName)
            .idntyDt(NOW)
            .fntcUtztnNo(fintechUseNum)
            .rprsYn(true)
            .sttsCd(MemberBankAccountStatus.ACTIVE)
            .crtDt(NOW)
            .build();
    }

    private Member createMember(
        Long sn,
        String name,
        LocalDate birthDate,
        byte[] telnoEnc,
        MemberStatus status,
        String pinHash,
        Instant crtDt
    ) {
        Member member = Member.builder()
            .rlnm(name)
            .brdt(birthDate)
            .telnoEnc(telnoEnc)
            .sttsCd(status)
            .crtDt(crtDt)
            .mdfcnDt(crtDt)
            .build();
        ReflectionTestUtils.setField(member, "sn", sn);
        ReflectionTestUtils.setField(member, "pinHash", pinHash);
        return member;
    }

    private MemberCredential createLocalCredential(Long memberSn, String loginId) {
        MemberCredential cred = MemberCredential.builder()
            .mbrSn(memberSn)
            .certTypeCd(CredentialType.LOCAL)
            .lgnId(loginId)
            .pswdHash("$2a$hash")
            .crtDt(NOW)
            .build();
        ReflectionTestUtils.setField(cred, "sn", memberSn * 10);
        return cred;
    }
}
