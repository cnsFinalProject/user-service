package com.br.common.error;

import com.br.common.web.TraceIdFilter;
import feign.RetryableException;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 모든 예외를 명세의 Error {code, message, fieldErrors, details, traceId}로 바꾼다.
 * 서비스 코드는 BusinessException만 던지고, 응답 모양은 여기서만 만든다.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> handleBusiness(BusinessException e) {
        ErrorCode code = e.getErrorCode();
        if (code.status().is5xxServerError()) {
            log.error("{} {}", code.name(), e.getMessage(), e);
        } else {
            log.info("{} {}", code.name(), e.getMessage());
        }
        return respond(code, e.getMessage(), List.of(), e.getDetails());
    }

    /** @RequestBody의 @Valid 실패 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleBodyValidation(MethodArgumentNotValidException e) {
        List<ErrorResponse.FieldError> fieldErrors = e.getBindingResult().getFieldErrors().stream()
                .map(fe -> new ErrorResponse.FieldError(fe.getField(), fe.getDefaultMessage()))
                .toList();
        return validationFailed(fieldErrors);
    }

    /** @PathVariable, @RequestParam에 붙인 제약(@Min 등) 실패 */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ErrorResponse> handleParameterValidation(HandlerMethodValidationException e) {
        List<ErrorResponse.FieldError> fieldErrors = e.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream()
                        .map(error -> new ErrorResponse.FieldError(
                                result.getMethodParameter().getParameterName(),
                                error.getDefaultMessage())))
                .toList();
        return validationFailed(fieldErrors);
    }

    /** JSON이 깨졌거나 타입이 안 맞음, 필수 칸·헤더·파일이 빠짐 */
    @ExceptionHandler({
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class,
            MissingRequestHeaderException.class,
            MissingServletRequestPartException.class,
            HttpMediaTypeNotSupportedException.class
    })
    public ResponseEntity<ErrorResponse> handleMalformed(Exception e) {
        log.info("VALIDATION_FAILED {}", e.getMessage());
        return validationFailed(List.of());
    }

    /** 다른 서비스를 부르다 시간 초과나 연결 실패. 다시 보내지 않고 바로 503으로 답한다. */
    @ExceptionHandler(RetryableException.class)
    public ResponseEntity<ErrorResponse> handleUpstreamTimeout(RetryableException e) {
        log.warn("UPSTREAM_UNAVAILABLE {}", e.getMessage());
        CommonErrorCode code = CommonErrorCode.UPSTREAM_UNAVAILABLE;
        return respond(code, code.message(), List.of(), Map.of());
    }

    /** 없는 주소, 맞지 않는 메서드. gateway와 같이 404 NOT_FOUND로 답한다. */
    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class})
    public ResponseEntity<ErrorResponse> handleNotFound(Exception e) {
        return respond(CommonErrorCode.NOT_FOUND, CommonErrorCode.NOT_FOUND.message(), List.of(), Map.of());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception e) {
        log.error("INTERNAL_ERROR", e);
        return respond(CommonErrorCode.INTERNAL_ERROR, CommonErrorCode.INTERNAL_ERROR.message(), List.of(), Map.of());
    }

    private ResponseEntity<ErrorResponse> validationFailed(List<ErrorResponse.FieldError> fieldErrors) {
        CommonErrorCode code = CommonErrorCode.VALIDATION_FAILED;
        return respond(code, code.message(), fieldErrors, Map.of());
    }

    private ResponseEntity<ErrorResponse> respond(ErrorCode code, String message,
                                                  List<ErrorResponse.FieldError> fieldErrors,
                                                  Map<String, Object> details) {
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        return ResponseEntity.status(code.status())
                .body(ErrorResponse.of(code, message, fieldErrors, details, traceId));
    }
}
