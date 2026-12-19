package com.br.user.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public record TermsAgreementRequest(
    @NotNull List<@NotNull @Valid AgreementItem> agreements
) {
    public record AgreementItem(
        @NotBlank String termsId,
        @NotBlank String version,
        @NotNull Boolean agreed
    ) {
    }
}
