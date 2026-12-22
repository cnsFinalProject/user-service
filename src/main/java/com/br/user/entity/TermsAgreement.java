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
 * 약관 동의 이력 엔티티 (tb_trms_agre_l).
 * 추가 전용(append-only)이며, 회원가입 시 본인인증 완료(API-USR-05) 트랜잭션에서 3건을 함께 저장한다.
 */
@Entity
@Table(name = "tb_trms_agre_l")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TermsAgreement {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "sn")
    private Long sn;

    @Column(name = "mbr_sn", nullable = false)
    private Long mbrSn;

    @Enumerated(EnumType.STRING)
    @Column(name = "trms_cd", nullable = false, length = 30)
    private TermsCode trmsCd;

    @Column(name = "trms_ver", nullable = false, length = 20)
    private String trmsVer;

    @Column(name = "agre_yn", nullable = false)
    private boolean agreYn;

    @Column(name = "agre_dt", nullable = false)
    private Instant agreDt;

    @Column(name = "frst_rgtr_id", nullable = false, length = 50)
    private String frstRgtrId;

    @Column(name = "crt_dt", nullable = false, updatable = false)
    private Instant crtDt;

    @Column(name = "last_mdfr_id", nullable = false, length = 50)
    private String lastMdfrId;

    @Column(name = "mdfcn_dt", nullable = false)
    private Instant mdfcnDt;

    @Builder
    private TermsAgreement(
        Long mbrSn,
        TermsCode trmsCd,
        String trmsVer,
        boolean agreYn,
        Instant agreDt,
        String frstRgtrId,
        Instant crtDt,
        String lastMdfrId,
        Instant mdfcnDt
    ) {
        Instant now = crtDt != null ? crtDt : Instant.now();
        String actor = frstRgtrId != null ? frstRgtrId : "SVC:user-service";
        this.mbrSn = mbrSn;
        this.trmsCd = trmsCd;
        this.trmsVer = trmsVer;
        this.agreYn = agreYn;
        this.agreDt = agreDt != null ? agreDt : now;
        this.frstRgtrId = actor;
        this.crtDt = now;
        this.lastMdfrId = lastMdfrId != null ? lastMdfrId : actor;
        this.mdfcnDt = mdfcnDt != null ? mdfcnDt : now;
    }
}
