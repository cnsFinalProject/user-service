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
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 회원 기본 엔티티 (tb_mbr_m).
 * 본인인증 완료 시 PENDING으로 처음 저장되며, 주계좌·PIN 설정까지 마치면 ACTIVE가 된다.
 * 로그인 아이디·비밀번호·카카오 번호는 MemberCredential(tb_mbr_crdnl_m)에 분리 저장한다.
 */
@Entity
@Table(name = "tb_mbr_m")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Member {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "sn")
    private Long sn;

    @Column(name = "rlnm", length = 50)
    private String rlnm;

    @Column(name = "brdt")
    private LocalDate brdt;

    @Column(name = "telno_enc", columnDefinition = "VARBINARY(255)")
    private byte[] telnoEnc;

    @Column(name = "telno_hash", length = 64, columnDefinition = "CHAR(64)")
    private String telnoHash;

    @Column(name = "ci_hash", length = 64, columnDefinition = "CHAR(64)")
    private String ciHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "stts_cd", nullable = false, length = 20)
    private MemberStatus sttsCd;

    @Column(name = "pin_hash", length = 100)
    private String pinHash;

    @Column(name = "pin_fail_cnt", nullable = false)
    private int pinFailCnt;

    @Column(name = "pin_lck_dt")
    private Instant pinLckDt;

    @Column(name = "frst_rgtr_id", nullable = false, length = 50)
    private String frstRgtrId;

    @Column(name = "crt_dt", nullable = false, updatable = false)
    private Instant crtDt;

    @Column(name = "last_mdfr_id", nullable = false, length = 50)
    private String lastMdfrId;

    @Column(name = "mdfcn_dt", nullable = false)
    private Instant mdfcnDt;

    @Column(name = "whdwl_dt")
    private Instant whdwlDt;

    @Builder
    private Member(
        String rlnm,
        LocalDate brdt,
        byte[] telnoEnc,
        String telnoHash,
        String ciHash,
        MemberStatus sttsCd,
        String frstRgtrId,
        Instant crtDt,
        String lastMdfrId,
        Instant mdfcnDt
    ) {
        Instant now = crtDt != null ? crtDt : Instant.now();
        String actor = frstRgtrId != null ? frstRgtrId : "SVC:user-service";
        this.rlnm = rlnm;
        this.brdt = brdt;
        this.telnoEnc = telnoEnc;
        this.telnoHash = telnoHash;
        this.ciHash = ciHash;
        this.sttsCd = sttsCd != null ? sttsCd : MemberStatus.PENDING;
        this.pinFailCnt = 0;
        this.frstRgtrId = actor;
        this.crtDt = now;
        this.lastMdfrId = lastMdfrId != null ? lastMdfrId : actor;
        this.mdfcnDt = mdfcnDt != null ? mdfcnDt : now;
    }

    /**
     * PENDING 상태의 가입 대기가 만료 기준 시각(생성 후 7일)을 지났는지 판정한다.
     */
    public boolean isPendingExpired(Instant pendingExpirationCutoff) {
        return this.sttsCd == MemberStatus.PENDING
            && this.crtDt != null
            && !this.crtDt.isAfter(pendingExpirationCutoff);
    }
}
