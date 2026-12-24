package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.br.common.error.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("공용 비밀번호 정책 검증기 단위 테스트")
class PasswordPolicyValidatorTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "abcd123!",
        "Baro2026@",
        "a1!가나다라마"
    })
    void 정책을_충족하고_확인값이_일치하면_통과한다(String validPassword) {
        assertThatCode(() -> PasswordPolicyValidator.validate(validPassword, validPassword))
            .doesNotThrowAnyException();
        assertThat(PasswordPolicyValidator.isValidFormat(validPassword)).isTrue();
    }

    @Test
    void UTF8_정확히_72바이트인_비밀번호는_통과하고_73바이트는_거절한다() {
        String bytes72 = "a1!" + "b".repeat(69);
        String bytes73 = "a1!" + "b".repeat(70);
        // 한글 1글자는 UTF-8 3바이트: "a1!"(3) + 23*3(69) = 72바이트, 24*3 = 75바이트
        String korean72 = "a1!" + "가".repeat(23);
        String korean75 = "a1!" + "가".repeat(24);

        assertThatCode(() -> PasswordPolicyValidator.validate(bytes72, bytes72)).doesNotThrowAnyException();
        assertThatCode(() -> PasswordPolicyValidator.validate(korean72, korean72)).doesNotThrowAnyException();

        assertThatThrownBy(() -> PasswordPolicyValidator.validate(bytes73, bytes73))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PASSWORD_POLICY);
        assertThatThrownBy(() -> PasswordPolicyValidator.validate(korean75, korean75))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PASSWORD_POLICY);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "abc123!",      // 7자 미만
        "ABCD123!",     // 소문자 없음
        "abcdefgh!",    // 숫자 없음
        "abcdefg1",     // 특수문자 없음
        "abc 1234!",    // 공백 포함
        " abcd123!",    // 앞 공백(strip 금지)
        "abcd123! ",    // 뒤 공백(strip 금지)
        "a1!\u2003bcde", // 유니코드 EM SPACE(U+2003)
        "a1!\u00A0bcde"  // 유니코드 NBSP(U+00A0)
    })
    void 정책_위반_비밀번호는_422_PASSWORD_POLICY를_던진다(String invalidPassword) {
        assertThatThrownBy(() -> PasswordPolicyValidator.validate(invalidPassword, invalidPassword))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PASSWORD_POLICY);
    }

    @Test
    void 비밀번호와_확인값이_다르면_422_PASSWORD_CONFIRM_MISMATCH를_던진다() {
        assertThatThrownBy(() -> PasswordPolicyValidator.validate("Baro2026!", "Baro2026?"))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(UserErrorCode.PASSWORD_CONFIRM_MISMATCH);
    }
}
