package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.service.AccountRecoveryPersistenceService.ActiveLocalAccount;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("API-USR-17·18 계정 복구 DB 트랜잭션 서비스 단위 테스트")
class AccountRecoveryPersistenceServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T05:00:00Z");
    private static final Instant JOINED_AT = Instant.parse("2026-12-10T01:00:00Z");

    @Mock
    private MemberRepository memberRepository;
    @Mock
    private MemberCredentialRepository memberCredentialRepository;

    private AccountRecoveryPersistenceService persistenceService;

    @BeforeEach
    void setUp() {
        persistenceService = new AccountRecoveryPersistenceService(memberRepository, memberCredentialRepository);
    }

    @Test
    void 바인딩된_회원번호와_CI가_일치하는_ACTIVE_LOCAL_계정을_반환한다() {
        Member member = createMember(42L, MemberStatus.ACTIVE, "ci-1");
        MemberCredential cred = createLocalCredential(100L, 42L, "baro2026", "$2a$old");
        when(memberRepository.findById(42L)).thenReturn(Optional.of(member));
        when(memberCredentialRepository.findByMbrSnAndCertTypeCd(42L, CredentialType.LOCAL))
            .thenReturn(Optional.of(cred));

        Optional<ActiveLocalAccount> result = persistenceService.findActiveLocalAccount(42L, "ci-1");

        assertThat(result).contains(new ActiveLocalAccount(42L, 100L, "baro2026", "$2a$old", JOINED_AT));
    }

    @Test
    void 바인딩된_회원의_CI가_다르면_다른_회원으로_재매핑하지_않고_빈_값을_반환한다() {
        Member member = createMember(42L, MemberStatus.ACTIVE, "ci-other");
        when(memberRepository.findById(42L)).thenReturn(Optional.of(member));

        Optional<ActiveLocalAccount> result = persistenceService.findActiveLocalAccount(42L, "ci-1");

        assertThat(result).isEmpty();
        verifyNoInteractions(memberCredentialRepository);
    }

    @Test
    void 탈퇴하거나_PENDING인_회원은_조회_대상에서_제외한다() {
        Member withdrawn = createMember(42L, MemberStatus.WITHDRAWN, "ci-1");
        when(memberRepository.findByCiHash("ci-1")).thenReturn(Optional.of(withdrawn));

        assertThat(persistenceService.findActiveLocalAccount(null, "ci-1")).isEmpty();
        verifyNoInteractions(memberCredentialRepository);
    }

    @Test
    void 조건부_비밀번호_해시_업데이트는_1건_갱신일_때만_true를_반환한다() {
        when(memberCredentialRepository.updatePasswordHashIfMatches(100L, "$2a$old", "$2a$new", NOW))
            .thenReturn(1, 0);

        assertThat(persistenceService.updatePasswordHashIfMatches(100L, "$2a$old", "$2a$new", NOW)).isTrue();
        assertThat(persistenceService.updatePasswordHashIfMatches(100L, "$2a$old", "$2a$new", NOW)).isFalse();
        verify(memberCredentialRepository, org.mockito.Mockito.times(2))
            .updatePasswordHashIfMatches(100L, "$2a$old", "$2a$new", NOW);
    }

    private Member createMember(Long sn, MemberStatus status, String ciHash) {
        Member member = Member.builder()
            .ciHash(ciHash)
            .sttsCd(status)
            .crtDt(JOINED_AT)
            .build();
        ReflectionTestUtils.setField(member, "sn", sn);
        return member;
    }

    private MemberCredential createLocalCredential(Long sn, Long memberSn, String loginId, String pswdHash) {
        MemberCredential cred = MemberCredential.builder()
            .mbrSn(memberSn)
            .certTypeCd(CredentialType.LOCAL)
            .lgnId(loginId)
            .pswdHash(pswdHash)
            .crtDt(JOINED_AT)
            .build();
        ReflectionTestUtils.setField(cred, "sn", sn);
        return cred;
    }
}
