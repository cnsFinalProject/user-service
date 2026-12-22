package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("개인정보 AES-256-GCM 암호화 · 해시 · 마스킹 단위 테스트")
class PiiCryptoServiceTest {

    private static final String VALID_BASE64_KEY = Base64.getEncoder().encodeToString(new byte[32]);

    @Test
    void 휴대폰_번호를_정규화해_암호화하고_복호화하면_원문이_일치하며_매번_다른_IV를_쓴다() {
        MockEnvironment env = new MockEnvironment().withProperty("dummy", "1");
        env.setActiveProfiles("prod");
        PiiCryptoService service = new PiiCryptoService(VALID_BASE64_KEY, env);

        byte[] enc1 = service.encryptPhone("010-1234-5678");
        byte[] enc2 = service.encryptPhone("01012345678");

        assertThat(enc1).isNotEqualTo(enc2);
        assertThat(service.decryptPhone(enc1)).isEqualTo("01012345678");
        assertThat(service.decryptPhone(enc2)).isEqualTo("01012345678");
        assertThat(service.hashPhone("010-1234-5678")).isEqualTo(service.hashPhone("01012345678"));
        assertThat(service.hashCi("test-ci-value")).hasSize(64);
    }

    @Test
    void prod_프로필에서_암호화_키가_누락되거나_길이가_다르면_즉시_기동에_실패한다() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        assertThatThrownBy(() -> new PiiCryptoService("", prodEnv))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new PiiCryptoService("not-base64!!!", prodEnv))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new PiiCryptoService(Base64.getEncoder().encodeToString(new byte[16]), prodEnv))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void local과_test_프로필에서는_키가_비어_있어도_임시_키로_동작한다() {
        MockEnvironment testEnv = new MockEnvironment();
        testEnv.setActiveProfiles("test");

        PiiCryptoService service = new PiiCryptoService("", testEnv);
        byte[] encrypted = service.encryptPhone("01099998888");
        assertThat(service.decryptPhone(encrypted)).isEqualTo("01099998888");
    }

    @Test
    void 생년월일_휴대폰_아이디_마스킹이_공유_명세_규칙과_일치한다() {
        assertThat(PersonalInfoMasker.maskBirthDate(LocalDate.of(1999, 4, 15))).isEqualTo("1999.04.**");
        assertThat(PersonalInfoMasker.maskPhone("01012345678")).isEqualTo("010-****-5678");
        assertThat(PersonalInfoMasker.maskPhone("010-123-4567")).isEqualTo("010-***-4567");
        assertThat(PersonalInfoMasker.maskLoginId("baro2026")).isEqualTo("ba******");
    }
}
