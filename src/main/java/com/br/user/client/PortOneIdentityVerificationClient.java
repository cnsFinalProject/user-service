package com.br.user.client;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.IdentityVerificationRejectedException.Reason;
import com.br.user.config.PortOneClientConfig;
import com.br.user.config.PortOneProperties;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 포트원 V2 HTTP API({@code GET /identity-verifications/{id}})를 {@link RestClient}로 직접 호출하는 실제 본인인증 구현체.
 *
 * <p>보안 원칙:
 * <ul>
 *   <li>클라이언트가 전달한 개인정보를 신뢰하지 않고 서버가 포트원에서 직접 재조회한다.</li>
 *   <li>API Secret 및 개인정보({@code ci}, {@code name}, {@code birthDate}, {@code phoneNumber})와
 *       외부 응답 본문은 로그에 남기지 않는다.</li>
 *   <li>타임아웃·5xx 등 일시 장애는 {@link CommonErrorCode#UPSTREAM_UNAVAILABLE}로 변환해 호출자가 재조회할 수 있게 한다(P2).</li>
 * </ul>
 */
@Slf4j
@Component
@Profile("!local & !test")
public class PortOneIdentityVerificationClient implements IdentityVerificationClient {

    private static final String VERIFIED_STATUS = "VERIFIED";
    private static final Pattern SAFE_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

    private final RestClient restClient;
    private final PortOneProperties properties;

    public PortOneIdentityVerificationClient(
        @Qualifier(PortOneClientConfig.PORTONE_REST_CLIENT_BEAN) RestClient restClient,
        PortOneProperties properties
    ) {
        this.restClient = restClient;
        this.properties = properties;
    }

    @Override
    public VerifiedIdentity verify(String identityVerificationId) {
        validateIdentityVerificationId(identityVerificationId);

        PortOneIdentityResponse response = fetchVerification(identityVerificationId);
        return toVerifiedIdentity(identityVerificationId, response);
    }

    private void validateIdentityVerificationId(String identityVerificationId) {
        if (identityVerificationId == null
            || !SAFE_ID_PATTERN.matcher(identityVerificationId).matches()
            || identityVerificationId.contains("..")) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
    }

    private PortOneIdentityResponse fetchVerification(String identityVerificationId) {
        try {
            PortOneIdentityResponse response = restClient.get()
                .uri(uriBuilder -> {
                    uriBuilder.path("/identity-verifications/{identityVerificationId}");
                    if (properties.storeId() != null) {
                        uriBuilder.queryParam("storeId", properties.storeId());
                    }
                    return uriBuilder.build(identityVerificationId);
                })
                .retrieve()
                .body(PortOneIdentityResponse.class);

            if (response == null) {
                log.error("포트원 본인인증 응답 본문이 비어 있습니다.");
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }
            return response;
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == HttpStatus.NOT_FOUND.value()) {
                log.warn("포트원 본인인증 내역을 찾지 못했습니다. status=404");
                throw new IdentityVerificationRejectedException(
                    Reason.NOT_FOUND,
                    "본인인증 내역을 찾을 수 없습니다."
                );
            }
            if (status == HttpStatus.UNAUTHORIZED.value() || status == HttpStatus.FORBIDDEN.value()) {
                log.error("포트원 API 인증에 실패했습니다. status={}", status);
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }
            if (status == HttpStatus.TOO_MANY_REQUESTS.value() || e.getStatusCode().is5xxServerError()) {
                log.error("포트원 본인인증 API 일시 오류가 발생했습니다. status={}", status);
                throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
            }
            log.warn("포트원 본인인증 조회가 거절되었습니다. status={}", status);
            throw new IdentityVerificationRejectedException(
                Reason.NOT_VERIFIED,
                "본인인증 조회 요청이 거절되었습니다."
            );
        } catch (RestClientException e) {
            log.error(
                "포트원 본인인증 조회 중 통신 또는 응답 처리 오류가 발생했습니다. exception={}",
                e.getClass().getSimpleName()
            );
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
    }

    private VerifiedIdentity toVerifiedIdentity(String requestedId, PortOneIdentityResponse response) {
        if (!VERIFIED_STATUS.equals(response.status())) {
            log.warn("포트원 본인인증이 완료 상태가 아닙니다. status={}", sanitizeStatus(response.status()));
            throw new IdentityVerificationRejectedException(
                Reason.NOT_VERIFIED,
                "본인인증이 완료되지 않았습니다."
            );
        }

        if (!requestedId.equals(response.id())) {
            log.warn("포트원 본인인증 응답 ID가 요청과 일치하지 않습니다.");
            throw new IdentityVerificationRejectedException(
                Reason.RESPONSE_MISMATCH,
                "본인인증 응답 식별자가 일치하지 않습니다."
            );
        }

        VerifiedCustomer customer = response.verifiedCustomer();
        if (customer == null
            || isBlank(customer.ci())
            || isBlank(customer.name())
            || isBlank(customer.birthDate())
            || isBlank(customer.phoneNumber())
            || response.verifiedAt() == null) {
            log.warn("포트원 본인인증 응답에 필수 본인 정보가 누락되었습니다.");
            throw new IdentityVerificationRejectedException(
                Reason.INCOMPLETE_CUSTOMER,
                "본인인증 결과에 필수 정보가 누락되었습니다."
            );
        }

        LocalDate birthDate;
        try {
            birthDate = LocalDate.parse(customer.birthDate().strip());
        } catch (DateTimeParseException e) {
            log.warn("포트원 본인인증 생년월일 형식이 올바르지 않습니다.");
            throw new IdentityVerificationRejectedException(
                Reason.INCOMPLETE_CUSTOMER,
                "본인인증 생년월일 형식이 올바르지 않습니다."
            );
        }

        return new VerifiedIdentity(
            requestedId,
            customer.ci().strip(),
            customer.name().strip(),
            birthDate,
            customer.phoneNumber().strip(),
            response.verifiedAt()
        );
    }

    private static String sanitizeStatus(String status) {
        if ("READY".equals(status) || "FAILED".equals(status)) {
            return status;
        }
        return "UNKNOWN";
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    record PortOneIdentityResponse(
        String status,
        String id,
        VerifiedCustomer verifiedCustomer,
        Instant verifiedAt
    ) {
    }

    record VerifiedCustomer(
        String ci,
        String name,
        String birthDate,
        String phoneNumber
    ) {
    }
}
