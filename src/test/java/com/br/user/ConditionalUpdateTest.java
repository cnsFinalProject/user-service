package com.br.user;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.common.persistence.ConditionalUpdate;
import org.junit.jupiter.api.Test;

class ConditionalUpdateTest {

    @Test
    void 한_줄이_바뀌면_통과() {
        assertThatCode(() -> ConditionalUpdate.require(1, () -> "SIGNING")).doesNotThrowAnyException();
    }

    @Test
    void 바뀐_줄이_없으면_409_INVALID_STATE와_지금_상태() {
        assertThatThrownBy(() -> ConditionalUpdate.require(0, () -> "CANCELLED"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    org.assertj.core.api.Assertions.assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_STATE);
                    org.assertj.core.api.Assertions.assertThat(e.getDetails()).containsEntry("status", "CANCELLED");
                });
    }
}
