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
 * 회원 로그인 수단 엔티티 (tb_mbr_crdnl_m).
 * 한 회원이 자체 로그인(LOCAL: lgn_id + pswd_hash)과 카카오 연동(KAKAO: offr_mbr_no)을 각각 하나씩 가질 수 있다.
 * 팀 규칙상 @ManyToOne 대신 회원 일련번호(mbrSn) 값으로만 참조한다.
 */
@Entity
@Table(name = "tb_mbr_crdnl_m")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MemberCredential {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "sn")
    private Long sn;

    @Column(name = "mbr_sn", nullable = false)
    private Long mbrSn;

    @Enumerated(EnumType.STRING)
    @Column(name = "cert_type_cd", nullable = false, length = 10)
    private CredentialType certTypeCd;

    @Column(name = "lgn_id", length = 50)
    private String lgnId;

    @Column(name = "pswd_hash", length = 100)
    private String pswdHash;

    @Column(name = "offr_mbr_no", length = 64)
    private String offrMbrNo;

    @Column(name = "last_lgn_dt")
    private Instant lastLgnDt;

    @Column(name = "crt_dt", nullable = false, updatable = false)
    private Instant crtDt;

    @Column(name = "mdfcn_dt", nullable = false)
    private Instant mdfcnDt;

    @Builder
    private MemberCredential(
        Long mbrSn,
        CredentialType certTypeCd,
        String lgnId,
        String pswdHash,
        String offrMbrNo,
        Instant crtDt,
        Instant mdfcnDt
    ) {
        Instant now = crtDt != null ? crtDt : Instant.now();
        this.mbrSn = mbrSn;
        this.certTypeCd = certTypeCd;
        this.lgnId = lgnId;
        this.pswdHash = pswdHash;
        this.offrMbrNo = offrMbrNo;
        this.crtDt = now;
        this.mdfcnDt = mdfcnDt != null ? mdfcnDt : now;
    }
}
