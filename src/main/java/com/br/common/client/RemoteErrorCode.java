package com.br.common.client;

import com.br.common.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** 다른 서비스가 보낸 오류 코드. 이 서비스의 enum에 없는 코드(PARTY_NOT_FOUND 등)도 그대로 담는다. */
public record RemoteErrorCode(String name, HttpStatus status, String message) implements ErrorCode {
}
