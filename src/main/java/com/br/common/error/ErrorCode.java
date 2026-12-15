package com.br.common.error;

import org.springframework.http.HttpStatus;

/**
 * API 명세 '오류 코드' 시트의 한 줄.
 * 공통 코드는 CommonErrorCode에, 서비스 전용 코드는 서비스마다 enum을 따로 만들어 이 인터페이스를 구현한다.
 */
public interface ErrorCode {

    /** 응답 code 칸에 그대로 나가는 이름. 예: INVALID_STATE */
    String name();

    HttpStatus status();

    /** 화면에 그대로 보여 줄 수 있는 기본 문장 */
    String message();
}
