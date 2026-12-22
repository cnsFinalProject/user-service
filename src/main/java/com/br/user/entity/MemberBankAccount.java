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
 * 회원 계좌 기본 엔티티 (tb_mbr_bacnt_m).
 * 대표계좌 유일성(rprs_key)은 DB 생성 컬럼과 UNIQUE 제약으로 보장한다.
 */
@Entity
@Table(name = "tb_mbr_bacnt_m")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MemberBankAccount {

    private static final String DEFAULT_ACTOR = "SVC:user-service";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "sn")
    private Long sn;

    @Column(name = "mbr_sn", nullable = false)
    private Long mbrSn;

    @Column(name = "bank_cd", nullable = false, length = 3, columnDefinition = "CHAR(3)")
    private String bankCd;

    @Column(name = "bacnt_no_enc", nullable = false, columnDefinition = "VARBINARY(255)")
    private byte[] bacntNoEnc;

    @Column(name = "bacnt_no_hash", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String bacntNoHash;

    @Column(name = "dpstr_nm", nullable = false, length = 50)
    private String dpstrNm;

    @Column(name = "idnty_dt", nullable = false)
    private Instant idntyDt;

    @Column(name = "fntc_utztn_no", length = 24, columnDefinition = "CHAR(24)")
    private String fntcUtztnNo;

    @Column(name = "rprs_yn", nullable = false)
    private boolean rprsYn;

    @Enumerated(EnumType.STRING)
    @Column(name = "stts_cd", nullable = false, length = 20)
    private MemberBankAccountStatus sttsCd;

    @Column(name = "frst_rgtr_id", nullable = false, length = 50)
    private String frstRgtrId;

    @Column(name = "crt_dt", nullable = false, updatable = false)
    private Instant crtDt;

    @Column(name = "last_mdfr_id", nullable = false, length = 50)
    private String lastMdfrId;

    @Column(name = "mdfcn_dt", nullable = false)
    private Instant mdfcnDt;

    @Builder
    private MemberBankAccount(
        Long mbrSn,
        String bankCd,
        byte[] bacntNoEnc,
        String bacntNoHash,
        String dpstrNm,
        Instant idntyDt,
        String fntcUtztnNo,
        boolean rprsYn,
        MemberBankAccountStatus sttsCd,
        String frstRgtrId,
        Instant crtDt,
        String lastMdfrId,
        Instant mdfcnDt
    ) {
        Instant now = crtDt != null ? crtDt : Instant.now();
        String actor = frstRgtrId != null ? frstRgtrId : DEFAULT_ACTOR;
        this.mbrSn = mbrSn;
        this.bankCd = bankCd;
        this.bacntNoEnc = bacntNoEnc;
        this.bacntNoHash = bacntNoHash;
        this.dpstrNm = dpstrNm;
        this.idntyDt = idntyDt != null ? idntyDt : now;
        this.fntcUtztnNo = fntcUtztnNo;
        this.rprsYn = rprsYn;
        this.sttsCd = sttsCd != null ? sttsCd : MemberBankAccountStatus.ACTIVE;
        this.frstRgtrId = actor;
        this.crtDt = now;
        this.lastMdfrId = lastMdfrId != null ? lastMdfrId : actor;
        this.mdfcnDt = mdfcnDt != null ? mdfcnDt : now;
    }
}
