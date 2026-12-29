package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.user.client.VerifiedIdentity;
import com.br.user.entity.CredentialType;
import com.br.user.entity.IdentityVerification;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.entity.TermsCode;
import com.br.user.repository.IdentityVerificationRepository;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.SignupReservationRepository.AgreedTermsRecord;
import com.br.user.repository.SignupReservationRepository.SignupReservation;
import com.br.user.repository.TermsAgreementRepository;
import com.br.user.service.SignupPersistenceService.ConfirmedSignup;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("API-USR-05 DB 단일 트랜잭션 확정 서비스 단위 테스트")
class SignupPersistenceServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-19T05:00:00Z");
    private static final Duration PENDING_EXPIRATION = Duration.ofDays(7);

    @Mock
    private MemberRepository memberRepository;

    @Mock
    private MemberCredentialRepository memberCredentialRepository;

    @Mock
    private TermsAgreementRepository termsAgreementRepository;

    @Mock
    private IdentityVerificationRepository identityVerificationRepository;

    private SignupPersistenceService persistenceService;

    @BeforeEach
    void setUp() {
        persistenceService = new SignupPersistenceService(
            memberRepository,
            memberCredentialRepository,
            termsAgreementRepository,
            identityVerificationRepository
        );
    }

    @Test
    void 신규_CI이면_회원_인증수단_약관3건_본인인증이력을_단일_트랜잭션으로_저장한다() {
        when(memberRepository.findByCiHash("ci-hash-1")).thenReturn(Optional.empty());
        when(memberCredentialRepository.findByLgnId("baro2026")).thenReturn(Optional.empty());
        when(memberRepository.findByTelnoHash("phone-hash-1")).thenReturn(Optional.empty());
        when(memberRepository.saveAndFlush(any(Member.class))).thenAnswer(inv -> {
            Member m = inv.getArgument(0);
            ReflectionTestUtils.setField(m, "sn", 101L);
            return m;
        });

        ConfirmedSignup result = persistenceService.confirmPendingMember(
            sampleReservation(),
            sampleAgreedTerms(),
            sampleVerified(),
            "ci-hash-1",
            "phone-hash-1",
            new byte[] {1, 2, 3},
            NOW,
            PENDING_EXPIRATION
        );

        assertThat(result.memberSn()).isEqualTo(101L);
        assertThat(result.resumeLoginId()).isNull();
        verify(memberCredentialRepository).saveAndFlush(any(MemberCredential.class));
        verify(termsAgreementRepository).saveAllAndFlush(anyList());
        verify(identityVerificationRepository).saveAndFlush(any(IdentityVerification.class));
    }

    @Test
    void 동일_CI의_ACTIVE_회원이_있으면_409_DUPLICATE_IDENTITY와_maskedLoginId를_반환한다() {
        Member active = Member.builder()
            .sttsCd(MemberStatus.ACTIVE)
            .crtDt(NOW.minus(Duration.ofDays(30)))
            .build();
        ReflectionTestUtils.setField(active, "sn", 10L);
        MemberCredential cred = MemberCredential.builder()
            .mbrSn(10L)
            .certTypeCd(CredentialType.LOCAL)
            .lgnId("existing01")
            .pswdHash("hash")
            .build();

        when(memberRepository.findByCiHash("ci-hash-1")).thenReturn(Optional.of(active));
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(10L, CredentialType.LOCAL))
            .thenReturn(Optional.of(cred));

        assertThatThrownBy(() -> persistenceService.confirmPendingMember(
            sampleReservation(), sampleAgreedTerms(), sampleVerified(),
            "ci-hash-1", "phone-hash-1", new byte[] {1}, NOW, PENDING_EXPIRATION
        ))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                BusinessException be = (BusinessException) ex;
                assertThat(be.getErrorCode()).isEqualTo(UserErrorCode.DUPLICATE_IDENTITY);
                assertThat(be.getDetails()).containsEntry("maskedLoginId", "ex********");
            });
        verifyNoInteractions(termsAgreementRepository, identityVerificationRepository);
    }

    @Test
    void 동일_CI의_유효한_PENDING_회원이_있으면_중복_저장_없이_resumeLoginId로_재개한다() {
        Instant existingCreatedAt = NOW.minus(Duration.ofDays(2));
        Member pending = Member.builder()
            .sttsCd(MemberStatus.PENDING)
            .crtDt(existingCreatedAt)
            .build();
        ReflectionTestUtils.setField(pending, "sn", 22L);
        MemberCredential cred = MemberCredential.builder()
            .mbrSn(22L)
            .certTypeCd(CredentialType.LOCAL)
            .lgnId("prevuser01")
            .pswdHash("old-hash")
            .build();

        when(memberRepository.findByCiHash("ci-hash-1")).thenReturn(Optional.of(pending));
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(22L, CredentialType.LOCAL))
            .thenReturn(Optional.of(cred));

        ConfirmedSignup result = persistenceService.confirmPendingMember(
            sampleReservation(), sampleAgreedTerms(), sampleVerified(),
            "ci-hash-1", "phone-hash-1", new byte[] {1}, NOW, PENDING_EXPIRATION
        );

        assertThat(result.memberSn()).isEqualTo(22L);
        assertThat(result.memberCreatedAt()).isEqualTo(existingCreatedAt);
        assertThat(result.resumeLoginId()).isEqualTo("prevuser01");
        verifyNoInteractions(termsAgreementRepository, identityVerificationRepository);
    }

    @Test
    void 동일_CI의_7일_경과_PENDING_회원은_만료_처리_후_신규_가입을_진행한다() {
        Member expiredPending = Member.builder()
            .sttsCd(MemberStatus.PENDING)
            .crtDt(NOW.minus(Duration.ofDays(8)))
            .build();
        ReflectionTestUtils.setField(expiredPending, "sn", 33L);

        when(memberRepository.findByCiHash("ci-hash-1")).thenReturn(Optional.of(expiredPending));
        when(memberRepository.expirePendingIfEligible(eq(33L), eq(NOW.minus(PENDING_EXPIRATION)), eq(NOW)))
            .thenReturn(1);
        when(memberCredentialRepository.findByLgnId("baro2026")).thenReturn(Optional.empty());
        when(memberRepository.findByTelnoHash("phone-hash-1")).thenReturn(Optional.empty());
        when(memberRepository.saveAndFlush(any(Member.class))).thenAnswer(inv -> {
            Member m = inv.getArgument(0);
            ReflectionTestUtils.setField(m, "sn", 102L);
            return m;
        });

        ConfirmedSignup result = persistenceService.confirmPendingMember(
            sampleReservation(), sampleAgreedTerms(), sampleVerified(),
            "ci-hash-1", "phone-hash-1", new byte[] {1}, NOW, PENDING_EXPIRATION
        );

        assertThat(result.memberSn()).isEqualTo(102L);
        assertThat(result.resumeLoginId()).isNull();
        verify(memberCredentialRepository).deleteByMbrSn(33L);
    }

    @Test
    void 다른_CI와_아이디여도_7일_경과_PENDING이_점유한_전화번호는_만료_해제_후_신규_가입한다() {
        Member expiredPhoneOwner = Member.builder()
            .sttsCd(MemberStatus.PENDING)
            .crtDt(NOW.minus(Duration.ofDays(8)))
            .build();
        ReflectionTestUtils.setField(expiredPhoneOwner, "sn", 44L);

        when(memberRepository.findByCiHash("ci-hash-new")).thenReturn(Optional.empty());
        when(memberCredentialRepository.findByLgnId("baro2026")).thenReturn(Optional.empty());
        when(memberRepository.findByTelnoHash("phone-hash-1")).thenReturn(Optional.of(expiredPhoneOwner));
        when(memberRepository.expirePendingIfEligible(eq(44L), eq(NOW.minus(PENDING_EXPIRATION)), eq(NOW)))
            .thenReturn(1);
        when(memberRepository.saveAndFlush(any(Member.class))).thenAnswer(inv -> {
            Member m = inv.getArgument(0);
            ReflectionTestUtils.setField(m, "sn", 103L);
            return m;
        });

        ConfirmedSignup result = persistenceService.confirmPendingMember(
            sampleReservation(), sampleAgreedTerms(), sampleVerified(),
            "ci-hash-new", "phone-hash-1", new byte[] {1}, NOW, PENDING_EXPIRATION
        );

        assertThat(result.memberSn()).isEqualTo(103L);
        verify(memberCredentialRepository).deleteByMbrSn(44L);
    }

    @Test
    void 최근_PENDING이나_ACTIVE가_점유한_전화번호로_다른_CI가_가입하면_409_DUPLICATE_IDENTITY를_던진다() {
        Member recentPending = Member.builder()
            .sttsCd(MemberStatus.PENDING)
            .crtDt(NOW.minus(Duration.ofDays(2)))
            .build();
        ReflectionTestUtils.setField(recentPending, "sn", 45L);

        when(memberRepository.findByCiHash("ci-hash-new")).thenReturn(Optional.empty());
        when(memberCredentialRepository.findByLgnId("baro2026")).thenReturn(Optional.empty());
        when(memberRepository.findByTelnoHash("phone-hash-1")).thenReturn(Optional.of(recentPending));

        assertThatThrownBy(() -> persistenceService.confirmPendingMember(
            sampleReservation(), sampleAgreedTerms(), sampleVerified(),
            "ci-hash-new", "phone-hash-1", new byte[] {1}, NOW, PENDING_EXPIRATION
        ))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                BusinessException be = (BusinessException) ex;
                assertThat(be.getErrorCode()).isEqualTo(UserErrorCode.DUPLICATE_IDENTITY);
                assertThat(be.getDetails()).doesNotContainKey("maskedLoginId");
            });
    }

    @Test
    void 동일_CI의_SUSPENDED와_WITHDRAWN_회원도_DUPLICATE_IDENTITY에_maskedLoginId를_포함한다() {
        for (MemberStatus status : new MemberStatus[] {MemberStatus.SUSPENDED, MemberStatus.WITHDRAWN}) {
            Member existing = Member.builder()
                .sttsCd(status)
                .crtDt(NOW.minus(Duration.ofDays(30)))
                .build();
            ReflectionTestUtils.setField(existing, "sn", 50L);
            MemberCredential cred = MemberCredential.builder()
                .mbrSn(50L)
                .certTypeCd(CredentialType.LOCAL)
                .lgnId("barouser99")
                .pswdHash("hash")
                .build();

            when(memberRepository.findByCiHash("ci-hash-1")).thenReturn(Optional.of(existing));
            when(memberCredentialRepository.findByMbrSnAndCertTypeCd(50L, CredentialType.LOCAL))
                .thenReturn(Optional.of(cred));

            assertThatThrownBy(() -> persistenceService.confirmPendingMember(
                sampleReservation(), sampleAgreedTerms(), sampleVerified(),
                "ci-hash-1", "phone-hash-1", new byte[] {1}, NOW, PENDING_EXPIRATION
            ))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getErrorCode()).isEqualTo(UserErrorCode.DUPLICATE_IDENTITY);
                    assertThat(be.getDetails()).containsEntry("maskedLoginId", "ba********");
                });
        }
    }

    @Test
    void 동일_CI의_7일_경과_PENDING이_이미_EXPIRED로_전환된_경우_신규_가입을_진행한다() {
        Member expiredPending = Member.builder()
            .sttsCd(MemberStatus.PENDING)
            .crtDt(NOW.minus(Duration.ofDays(8)))
            .build();
        ReflectionTestUtils.setField(expiredPending, "sn", 34L);
        Member alreadyExpired = Member.builder()
            .sttsCd(MemberStatus.EXPIRED)
            .crtDt(NOW.minus(Duration.ofDays(8)))
            .build();
        ReflectionTestUtils.setField(alreadyExpired, "sn", 34L);

        when(memberRepository.findByCiHash("ci-hash-1")).thenReturn(Optional.of(expiredPending));
        when(memberRepository.expirePendingIfEligible(eq(34L), eq(NOW.minus(PENDING_EXPIRATION)), eq(NOW)))
            .thenReturn(0);
        when(memberRepository.findByIdForUpdate(34L)).thenReturn(Optional.of(alreadyExpired));
        when(memberCredentialRepository.findByLgnId("baro2026")).thenReturn(Optional.empty());
        when(memberRepository.findByTelnoHash("phone-hash-1")).thenReturn(Optional.empty());
        when(memberRepository.saveAndFlush(any(Member.class))).thenAnswer(inv -> {
            Member m = inv.getArgument(0);
            ReflectionTestUtils.setField(m, "sn", 104L);
            return m;
        });

        ConfirmedSignup result = persistenceService.confirmPendingMember(
            sampleReservation(), sampleAgreedTerms(), sampleVerified(),
            "ci-hash-1", "phone-hash-1", new byte[] {1}, NOW, PENDING_EXPIRATION
        );

        assertThat(result.memberSn()).isEqualTo(104L);
        assertThat(result.resumeLoginId()).isNull();
    }

    @Test
    void 배치가_먼저_EXPIRED로_커밋한_뒤_후속_아이디와_전화번호_조회가_스냅샷의_EXPIRED_회원을_읽어도_신규_가입한다() {
        Member expiredPending = Member.builder()
            .sttsCd(MemberStatus.PENDING)
            .crtDt(NOW.minus(Duration.ofDays(8)))
            .build();
        ReflectionTestUtils.setField(expiredPending, "sn", 35L);
        Member alreadyExpired = Member.builder()
            .sttsCd(MemberStatus.EXPIRED)
            .crtDt(NOW.minus(Duration.ofDays(8)))
            .build();
        ReflectionTestUtils.setField(alreadyExpired, "sn", 35L);
        MemberCredential snapshotCredential = MemberCredential.builder()
            .mbrSn(35L)
            .certTypeCd(CredentialType.LOCAL)
            .lgnId("baro2026")
            .pswdHash("old-hash")
            .build();

        when(memberRepository.findByCiHash("ci-hash-1")).thenReturn(Optional.of(expiredPending));
        when(memberRepository.expirePendingIfEligible(eq(35L), eq(NOW.minus(PENDING_EXPIRATION)), eq(NOW)))
            .thenReturn(0);
        when(memberRepository.findByIdForUpdate(35L)).thenReturn(Optional.of(alreadyExpired));
        when(memberCredentialRepository.findByLgnId("baro2026")).thenReturn(Optional.of(snapshotCredential));
        when(memberRepository.findById(35L)).thenReturn(Optional.of(alreadyExpired));
        when(memberRepository.findByTelnoHash("phone-hash-1")).thenReturn(Optional.of(alreadyExpired));
        when(memberRepository.saveAndFlush(any(Member.class))).thenAnswer(inv -> {
            Member m = inv.getArgument(0);
            ReflectionTestUtils.setField(m, "sn", 105L);
            return m;
        });

        ConfirmedSignup result = persistenceService.confirmPendingMember(
            sampleReservation(), sampleAgreedTerms(), sampleVerified(),
            "ci-hash-1", "phone-hash-1", new byte[] {1}, NOW, PENDING_EXPIRATION
        );

        assertThat(result.memberSn()).isEqualTo(105L);
        assertThat(result.resumeLoginId()).isNull();
        verify(memberCredentialRepository).deleteByMbrSn(35L);
    }

    @Test
    void 다른_CI의_전화번호_만료_경합에서_상대가_ACTIVE로_전환돼도_maskedLoginId를_노출하지_않는다() {
        Member expiredPhoneOwner = Member.builder()
            .sttsCd(MemberStatus.PENDING)
            .crtDt(NOW.minus(Duration.ofDays(8)))
            .build();
        ReflectionTestUtils.setField(expiredPhoneOwner, "sn", 46L);
        Member activatedPhoneOwner = Member.builder()
            .sttsCd(MemberStatus.ACTIVE)
            .crtDt(NOW.minus(Duration.ofDays(8)))
            .build();
        ReflectionTestUtils.setField(activatedPhoneOwner, "sn", 46L);

        when(memberRepository.findByCiHash("ci-hash-new")).thenReturn(Optional.empty());
        when(memberCredentialRepository.findByLgnId("baro2026")).thenReturn(Optional.empty());
        when(memberRepository.findByTelnoHash("phone-hash-1")).thenReturn(Optional.of(expiredPhoneOwner));
        when(memberRepository.expirePendingIfEligible(eq(46L), eq(NOW.minus(PENDING_EXPIRATION)), eq(NOW)))
            .thenReturn(0);
        when(memberRepository.findByIdForUpdate(46L)).thenReturn(Optional.of(activatedPhoneOwner));

        assertThatThrownBy(() -> persistenceService.confirmPendingMember(
            sampleReservation(), sampleAgreedTerms(), sampleVerified(),
            "ci-hash-new", "phone-hash-1", new byte[] {1}, NOW, PENDING_EXPIRATION
        ))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                BusinessException be = (BusinessException) ex;
                assertThat(be.getErrorCode()).isEqualTo(UserErrorCode.DUPLICATE_IDENTITY);
                assertThat(be.getDetails()).doesNotContainKey("maskedLoginId");
            });
    }

    private static SignupReservation sampleReservation() {
        return new SignupReservation("baro2026", "$2a$10$hash", "rt-hash", NOW.plus(Duration.ofMinutes(20)));
    }

    private static AgreedTermsRecord sampleAgreedTerms() {
        return new AgreedTermsRecord(NOW.minusSeconds(30), Map.of(
            TermsCode.SERVICE, "2026-12-01",
            TermsCode.PRIVACY, "2026-12-01",
            TermsCode.ESIGN, "2026-12-01"
        ));
    }

    private static VerifiedIdentity sampleVerified() {
        return new VerifiedIdentity(
            "iv_11112222333344445555666677778888",
            "raw-ci-value",
            "홍길동",
            LocalDate.of(1997, 5, 14),
            "01012345678",
            NOW.minusSeconds(5)
        );
    }
}
