package com.br.user.dto;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.net.URI;
import java.net.URISyntaxException;

@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = KakaoRedirectUri.Validator.class)
public @interface KakaoRedirectUri {

    String message() default "카카오 리다이렉트 주소 형식이 올바르지 않아요.";
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<KakaoRedirectUri, String> {
        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            if (value == null || value.isBlank()) {
                return true; // 필수 입력 검사는 @NotBlank에서 처리한다.
            }
            // TODO(결정필요): API 명세의 redirectUri 최대 길이를 확정한 뒤 두 요청에 동일하게 적용한다.
            try {
                return new URI(value).isAbsolute();
            } catch (URISyntaxException e) {
                return false;
            }
        }
    }
}
