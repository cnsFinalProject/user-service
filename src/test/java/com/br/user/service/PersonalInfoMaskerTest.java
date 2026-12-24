package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("개인정보 마스킹 유틸리티 단위 테스트")
class PersonalInfoMaskerTest {

    @ParameterizedTest
    @CsvSource({
        "김, *",
        "김철, 김*",
        "홍길동, 홍*동",
        "남궁민수, 남**수",
        "홍 길 동, 홍*동",
        "John Smith, J********"
    })
    void 실명을_규칙에_맞게_마스킹한다(String rawName, String expected) {
        assertThat(PersonalInfoMasker.maskName(rawName)).isEqualTo(expected);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\u2003"})
    void 비어있는_실명은_null을_반환한다(String blank) {
        assertThat(PersonalInfoMasker.maskName(blank)).isNull();
    }

    @Test
    void 휴대폰_뒤_4자리는_앞자리_0을_보존해_문자열로_추출한다() {
        assertThat(PersonalInfoMasker.extractPhoneLast4("01012340012")).isEqualTo("0012");
        assertThat(PersonalInfoMasker.extractPhoneLast4("010-9876-0543")).isEqualTo("0543");
        assertThat(PersonalInfoMasker.extractPhoneLast4("123")).isNull();
        assertThat(PersonalInfoMasker.extractPhoneLast4(null)).isNull();
    }
}
