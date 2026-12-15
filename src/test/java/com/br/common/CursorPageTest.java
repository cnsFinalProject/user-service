package com.br.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.common.page.CursorPage;
import java.util.List;
import org.junit.jupiter.api.Test;

class CursorPageTest {

    @Test
    void 하나_더_읽혔으면_잘라내고_다음_커서를_준다() {
        CursorPage<Integer> page = CursorPage.of(List.of(10, 9, 8), 2, String::valueOf);
        assertThat(page.items()).containsExactly(10, 9);
        assertThat(page.nextCursor()).isEqualTo("9");
    }

    @Test
    void 마지막_쪽이면_nextCursor는_null() {
        CursorPage<Integer> page = CursorPage.of(List.of(10, 9), 2, String::valueOf);
        assertThat(page.items()).containsExactly(10, 9);
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    void 쪽_크기를_범위_안으로_맞춘다() {
        assertThat(CursorPage.normalizeSize(null)).isEqualTo(CursorPage.DEFAULT_SIZE);
        assertThat(CursorPage.normalizeSize(0)).isEqualTo(CursorPage.DEFAULT_SIZE);
        assertThat(CursorPage.normalizeSize(500)).isEqualTo(CursorPage.MAX_SIZE);
    }
}
