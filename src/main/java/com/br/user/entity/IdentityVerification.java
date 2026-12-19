package com.br.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 본인인증 감사 이력 엔티티 (tb_onslf_cert_l).
 * (offr_cd, offr_dlng_id) 유일 제약으로 동일 포트원 인증 거래의 중복 사용을 DB 차원에서도 차단한다.
 */
@Entity
@Table(name = "tb_onslf_cert_l")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class IdentityVerification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "sn")
    private Long sn;

    @Column(name = "mbr_sn", nullable = false)
    private Long mbrSn;

    @Enumerated(EnumType.STRING)
    @Column(name = "prps_cd", nullable = false, length = 20)
    private IdentityVerificationPurpose prpsCd;

    @Column(name = "offr_cd", nullable = false, length = 30)
    private String offrCd;

    @Column(name = "offr_dlng_id", nullable = false, length = 64)
    private String offrDlngId;

    @Column(name = "rslt_cd", nullable = false, length = 20)
    private String rsltCd;

    @Column(name = "idnty_dt", nullable = false)
    private Instant idntyDt;

    @Column(name = "crt_dt", nullable = false, updatable = false)
    private Instant crtDt;

    @Builder
    private IdentityVerification(
        Long mbrSn,
        IdentityVerificationPurpose prpsCd,
        String offrCd,
        String offrDlngId,
        String rsltCd,
        Instant idntyDt,
        Instant crtDt
    ) {
        Instant now = crtDt != null ? crtDt : Instant.now();
        this.mbrSn = mbrSn;
        this.prpsCd = prpsCd;
        this.offrCd = offrCd;
        this.offrDlngId = offrDlngId;
        this.rsltCd = rsltCd;
        this.idntyDt = idntyDt != null ? idntyDt : now;
        this.crtDt = now;
    }
}
