package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("PIN 6자리 정책 검증기 단위 테스트")
class PinPolicyValidatorTest {

    private static final LocalDate BIRTH_DATE = LocalDate.of(1997, 4, 12);

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"12345", "1234567", "12a456", "111482", "482999", "123847", "847321", "090412", "970412"})
    void 규칙에_어긋나는_PIN은_거절한다(String invalidPin) {
        assertThat(PinPolicyValidator.isValid(invalidPin, BIRTH_DATE)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"258147", "901846", "482619", "809472"})
    void 규칙을_충족하는_안전한_6자리_PIN은_통과한다(String validPin) {
        assertThat(PinPolicyValidator.isValid(validPin, BIRTH_DATE)).isTrue();
    }

    @Test
    void 생년월일이_없어도_반복과_연속_숫자_검사는_정상_동작한다() {
        assertThat(PinPolicyValidator.isValid("258147", null)).isTrue();
        assertThat(PinPolicyValidator.isValid("111482", null)).isFalse();
    }
}
