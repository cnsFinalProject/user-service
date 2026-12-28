package com.br.user;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.user.client.MockIdentityVerificationClient;
import com.br.user.dto.CheckIdentityVerificationRequest;
import com.br.user.entity.CredentialType;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberBankAccountRepository;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.TermsAgreementRepository;
import com.br.user.service.PiiCryptoService;
import com.br.user.service.SeedService;
import com.br.user.service.SignerIdentityCheckService;
import com.br.user.service.SignupCompletePersistenceService;
import com.br.user.service.SignupPersistenceService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
@DisplayName("로컬 회원 시드 통합 검증")
class MemberSeedIntegrationTest {

    @Autowired
    private MemberRepository members;
    @Autowired
    private MemberCredentialRepository credentials;
    @Autowired
    private MemberBankAccountRepository accounts;
    @Autowired
    private TermsAgreementRepository terms;
    @Autowired
    private SignupPersistenceService signup;
    @Autowired
    private SignupCompletePersistenceService signupComplete;
    @Autowired
    private PiiCryptoService crypto;
    @Autowired
    private SignerIdentityCheckService signerCheck;
    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void 회원_8명을_한_번만_넣고_오픈뱅킹_시드와_같은_주계좌를_잇는다() {
        SeedService seed = seedWith(settings());

        seed.run(null);
        seed.run(null);

        assertThat(members.findAll()).hasSize(8)
            .allSatisfy(member -> assertThat(member.getSttsCd()).isEqualTo(MemberStatus.ACTIVE));
        assertThat(terms.count()).isEqualTo(8 * 5);
        assertThat(accounts.findAll()).hasSize(8);

        var second = credentials.findByLgnId("seed02").orElseThrow();
        assertThat(second.getCertTypeCd()).isEqualTo(CredentialType.LOCAL);
        assertThat(passwordEncoder.matches("test-pass-1", second.getPswdHash())).isTrue();
        var member = members.findById(second.getMbrSn()).orElseThrow();
        assertThat(member.getRlnm()).isEqualTo("시험회원2");
        assertThat(passwordEncoder.matches("135790", member.getPinHash())).isTrue();
        var account = accounts.findAll().stream()
            .filter(a -> a.getMbrSn().equals(member.getSn())).findFirst().orElseThrow();
        assertThat(account.getBankCd()).isEqualTo("902");
        assertThat(account.getFntcUtztnNo()).isEqualTo("120202600000000000000002");
        assertThat(crypto.decryptAccountNumber(account.getBacntNoEnc())).isEqualTo("902100000002");
        assertThat(account.getDpstrNm()).isEqualTo("시험회원2");
    }

    @Test
    void 시드_회원은_자기_본인인증으로만_서명_확인을_통과한다() {
        seedWith(settings()).run(null);
        long first = credentials.findByLgnId("seed01").orElseThrow().getMbrSn();

        assertThat(check("seed-01-sign1", first)).isTrue();
        assertThat(check("seed-01-sign1", first)).isTrue();
        assertThat(check("seed-01-sign2", first)).isTrue();
        assertThat(check("seed-02-sign1", first)).isFalse();
        assertThat(check("seed-09-sign1", first)).isFalse();
    }

    private boolean check(String identityVerificationId, long userId) {
        return signerCheck.checkSignerIdentity(new CheckIdentityVerificationRequest(identityVerificationId, userId)).match();
    }

    @Test
    void 설정이_비면_멈추지_않고_건너뛴다() {
        seedWith(settings().withProperty("SEED_NAME_08", "")).run(null);
        seedWith(settings().withProperty("PII_ENCRYPTION_KEY", "")).run(null);
        seedWith(settings().withProperty("SEED_NAME_08", "가".repeat(51))).run(null);

        assertThat(members.count()).isZero();
    }

    @Test
    void 이름은_50자까지_넣는다() {
        seedWith(settings().withProperty("SEED_NAME_08", "가".repeat(50))).run(null);

        assertThat(members.count()).isEqualTo(8);
    }

    private SeedService seedWith(MockEnvironment environment) {
        return new SeedService(members, new MockIdentityVerificationClient(environment), signup, signupComplete, crypto, passwordEncoder, environment);
    }

    private static MockEnvironment settings() {
        MockEnvironment environment = new MockEnvironment()
            .withProperty("PII_ENCRYPTION_KEY", "set")
            .withProperty("SEED_MEMBER_PASSWORD", "test-pass-1")
            .withProperty("SEED_MEMBER_PIN", "135790");
        for (int n = 1; n <= 8; n++) {
            environment.setProperty("SEED_NAME_0" + n, "시험회원" + n);
        }
        return environment;
    }
}
