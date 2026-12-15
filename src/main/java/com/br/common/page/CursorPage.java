package com.br.common.page;

import java.util.List;
import java.util.function.Function;

/**
 * 목록 응답 {items, nextCursor}. 마지막 쪽이면 nextCursor = null.
 * 요청은 ?cursor=&size= 로 받는다.
 */
public record CursorPage<T>(List<T> items, String nextCursor) {

    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 50;

    /**
     * size + 1개를 읽어 와서 넘기면 다음 쪽이 있는지 판단해 잘라 준다.
     *
     * @param fetched  DB에서 size + 1개까지 읽은 목록
     * @param size     요청한 쪽 크기
     * @param cursorOf 마지막 항목에서 다음 커서를 만드는 함수 (보통 id)
     */
    public static <T> CursorPage<T> of(List<T> fetched, int size, Function<T, String> cursorOf) {
        if (fetched.size() <= size) {
            return new CursorPage<>(List.copyOf(fetched), null);
        }
        List<T> items = List.copyOf(fetched.subList(0, size));
        return new CursorPage<>(items, cursorOf.apply(items.get(size - 1)));
    }

    /** 요청 size를 1 ~ MAX_SIZE로 맞춘다. 비어 있으면 DEFAULT_SIZE */
    public static int normalizeSize(Integer size) {
        if (size == null || size < 1) {
            return DEFAULT_SIZE;
        }
        return Math.min(size, MAX_SIZE);
    }
}
