package com.br.common.persistence;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 상태 바꾸기는 엔티티 값을 바꾸는 방식(더티 체킹)이 아니라
 * "UPDATE ... WHERE id = ? AND status = ?" 쿼리로 하고, 바뀐 줄 수를 여기서 확인한다.
 * 송금 시작과 취소가 동시에 와도 한쪽만 1줄을 바꾸고 다른 쪽은 409 INVALID_STATE가 된다.
 *
 * <pre>
 * &#64;Modifying(clearAutomatically = true, flushAutomatically = true)
 * &#64;Query("update Contract c set c.status = :to where c.id = :id and c.status = :from")
 * int changeStatus(long id, ContractStatus from, ContractStatus to);
 *
 * ConditionalUpdate.require(
 *         contractRepository.changeStatus(id, CONCLUDED, DISBURSING),
 *         () -&gt; contractRepository.findStatus(id));
 * </pre>
 */
public final class ConditionalUpdate {

    private ConditionalUpdate() {
    }

    /**
     * @param updatedRows   업데이트 쿼리가 바꾼 줄 수
     * @param currentStatus 0줄일 때 응답 details.status에 실을 지금 상태
     */
    public static void require(int updatedRows, Supplier<?> currentStatus) {
        if (updatedRows == 1) {
            return;
        }
        if (updatedRows == 0) {
            Object status = currentStatus.get();
            throw new BusinessException(CommonErrorCode.INVALID_STATE,
                    status == null ? Map.of() : Map.of("status", status.toString()));
        }
        throw new IllegalStateException("한 줄만 바뀌어야 하는데 " + updatedRows + "줄이 바뀌었다");
    }
}
