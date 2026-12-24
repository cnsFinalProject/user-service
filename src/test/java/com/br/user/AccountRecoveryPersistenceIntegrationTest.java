package com.br.user;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.service.AccountRecoveryPersistenceService;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@DisplayName("API-USR-17·18 실제 MariaDB 조건부 비밀번호 갱신 통합 검증")
class AccountRecoveryPersistenceIntegrationTest {

    @Autowired
    private MemberRepository memberRepository;

    @Autowired
    private MemberCredentialRepository memberCredentialRepository;

    @Autowired
    private AccountRecoveryPersistenceService persistenceService;

    @Test
    void 실제_MariaDB에서_예상_해시가_일치할_때만_비밀번호가_조건부_갱신된다() {
        Instant joinedAt = Instant.parse("2026-12-10T01:00:00Z");
        Instant updatedAt = Instant.parse("2026-12-24T06:00:00Z");
        String ciHash = "a".repeat(64);

        Member member = memberRepository.saveAndFlush(Member.builder()
            .rlnm("홍길동")
            .brdt(LocalDate.of(1995, 5, 10))
            .telnoEnc(new byte[] {1, 2, 3, 4})
            .telnoHash("b".repeat(64))
            .ciHash(ciHash)
            .sttsCd(MemberStatus.ACTIVE)
            .crtDt(joinedAt)
            .mdfcnDt(joinedAt)
            .build());
        MemberCredential cred = memberCredentialRepository.saveAndFlush(MemberCredential.builder()
            .mbrSn(member.getSn())
            .certTypeCd(CredentialType.LOCAL)
            .lgnId("baro_it_user")
            .pswdHash("$2a$10$initialHashValueForIntegrationTest00000000000000000000")
            .crtDt(joinedAt)
            .mdfcnDt(joinedAt)
            .build());

        try {
            var found = persistenceService.findActiveLocalAccount(member.getSn(), ciHash);
            assertThat(found).isPresent();
            assertThat(found.get().loginId()).isEqualTo("baro_it_user");

            // 예상 해시 불일치 시 갱신되지 않음
            boolean mismatchUpdated = persistenceService.updatePasswordHashIfMatches(
                cred.getSn(),
                "$2a$10$wrongExpectedHash",
                "$2a$10$shouldNotBeApplied",
                updatedAt
            );
            assertThat(mismatchUpdated).isFalse();
            assertThat(memberCredentialRepository.findById(cred.getSn()).orElseThrow().getPswdHash())
                .isEqualTo("$2a$10$initialHashValueForIntegrationTest00000000000000000000");

            // 예상 해시 일치 시 1건 갱신
            boolean matchedUpdated = persistenceService.updatePasswordHashIfMatches(
                cred.getSn(),
                "$2a$10$initialHashValueForIntegrationTest00000000000000000000",
                "$2a$10$newHashValueForIntegrationTest000000000000000000000000",
                updatedAt
            );
            assertThat(matchedUpdated).isTrue();
            assertThat(memberCredentialRepository.findById(cred.getSn()).orElseThrow().getPswdHash())
                .isEqualTo("$2a$10$newHashValueForIntegrationTest000000000000000000000000");
        } finally {
            memberCredentialRepository.deleteById(cred.getSn());
            memberRepository.deleteById(member.getSn());
        }
    }
}
