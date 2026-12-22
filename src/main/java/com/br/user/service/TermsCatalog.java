package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.TermsAgreementRequest.AgreementItem;
import com.br.user.dto.TermsItemResponse;
import com.br.user.entity.TermsCode;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * API-USR-03(약관 조회)과 API-USR-04(약관 동의 검증)가 공유하는 단일 약관 원본.
 */
@Component
public class TermsCatalog {

    public static final String CURRENT_VERSION = "2026-12-01";

    private static final List<TermsItemResponse> SIGNUP_TERMS = List.of(
        new TermsItemResponse(
            "terms-service",
            TermsCode.SERVICE,
            "서비스 이용약관",
            CURRENT_VERSION,
            true,
            "/terms/service"
        ),
        new TermsItemResponse(
            "terms-privacy",
            TermsCode.PRIVACY,
            "개인정보 수집 및 이용 동의",
            CURRENT_VERSION,
            true,
            "/terms/privacy"
        ),
        new TermsItemResponse(
            "terms-esign",
            TermsCode.ESIGN,
            "전자서명 방식 동의",
            CURRENT_VERSION,
            true,
            "/terms/esign"
        )
    );

    private static final List<TermsItemResponse> OPENBANKING_TERMS = List.of(
        new TermsItemResponse(
            "terms-ob-inquiry",
            TermsCode.OPENBANKING_INQUIRY,
            "오픈뱅킹 계좌 조회 동의",
            CURRENT_VERSION,
            true,
            "/terms/openbanking-inquiry"
        ),
        new TermsItemResponse(
            "terms-ob-withdraw",
            TermsCode.OPENBANKING_WITHDRAW,
            "오픈뱅킹 출금이체 동의",
            CURRENT_VERSION,
            true,
            "/terms/openbanking-withdraw"
        )
    );

    public List<TermsItemResponse> findByScope(String rawScope) {
        if (rawScope == null || rawScope.isBlank()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
        return switch (rawScope.strip()) {
            case "SIGNUP" -> SIGNUP_TERMS;
            case "OPENBANKING" -> OPENBANKING_TERMS;
            default -> throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        };
    }

    /**
     * API-USR-04 회원가입 필수 약관 3종(SERVICE, PRIVACY, ESIGN) 검증.
     * - 미동의(agreed=false) 또는 필수 약관 누락: 422 TERMS_REQUIRED
     * - 현재 약관 버전 불일치: 422 TERMS_VERSION_MISMATCH
     * - SIGNUP 범위 외 termsId 또는 중복 제출: 400 VALIDATION_FAILED
     */
    public Map<TermsCode, String> validateSignupAgreements(List<AgreementItem> items) {
        return validateRequiredAgreements(items, SIGNUP_TERMS, UserErrorCode.TERMS_REQUIRED);
    }

    /**
     * API-USR-08 오픈뱅킹 필수 약관 2종(OPENBANKING_INQUIRY, OPENBANKING_WITHDRAW) 검증.
     * - 미동의(agreed=false) 또는 필수 약관 누락: 422 CONSENT_REQUIRED
     * - 현재 약관 버전 불일치: 422 TERMS_VERSION_MISMATCH
     * - OPENBANKING 범위 외 termsId 또는 중복 제출: 400 VALIDATION_FAILED
     */
    public Map<TermsCode, String> validateOpenBankingAgreements(List<AgreementItem> items) {
        return validateRequiredAgreements(items, OPENBANKING_TERMS, UserErrorCode.CONSENT_REQUIRED);
    }

    private Map<TermsCode, String> validateRequiredAgreements(
        List<AgreementItem> items,
        List<TermsItemResponse> requiredTerms,
        UserErrorCode missingOrDisagreedCode
    ) {
        if (items == null || items.isEmpty()) {
            throw new BusinessException(missingOrDisagreedCode);
        }

        Map<String, TermsItemResponse> expectedByTermsId = new HashMap<>();
        for (TermsItemResponse term : requiredTerms) {
            expectedByTermsId.put(term.termsId(), term);
        }

        Map<TermsCode, String> validated = new EnumMap<>(TermsCode.class);
        for (AgreementItem item : items) {
            if (item == null || item.termsId() == null || item.termsId().isBlank()) {
                throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
            }
            TermsItemResponse expected = expectedByTermsId.get(item.termsId().strip());
            if (expected == null) {
                throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
            }
            if (!Boolean.TRUE.equals(item.agreed())) {
                throw new BusinessException(missingOrDisagreedCode);
            }
            if (item.version() == null || !expected.version().equals(item.version().strip())) {
                throw new BusinessException(UserErrorCode.TERMS_VERSION_MISMATCH);
            }
            if (validated.put(expected.code(), expected.version()) != null) {
                // 중복 약관 ID 거절
                throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
            }
        }

        if (validated.size() != requiredTerms.size()) {
            throw new BusinessException(missingOrDisagreedCode);
        }
        return validated;
    }
}
