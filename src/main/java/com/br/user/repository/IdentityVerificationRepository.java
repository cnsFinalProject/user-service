package com.br.user.repository;

import com.br.user.entity.IdentityVerification;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IdentityVerificationRepository extends JpaRepository<IdentityVerification, Long> {

    Optional<IdentityVerification> findByOffrCdAndOffrDlngId(String offrCd, String offrDlngId);

    /**
     * MariaDB REPEATABLE READ에서 INSERT IGNORE 중복(0건) 직후 이전 스냅샷이 아닌
     * 최신 커밋 행을 읽기 위한 잠금 읽기(Current Read, FOR SHARE).
     */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select iv from IdentityVerification iv where iv.offrCd = :offrCd and iv.offrDlngId = :offrDlngId")
    Optional<IdentityVerification> findByOffrCdAndOffrDlngIdForShare(
        @Param("offrCd") String offrCd,
        @Param("offrDlngId") String offrDlngId
    );

    /**
     * 팀 DB 규칙(7장 5번): 중복 키로 막는 감사 이력 저장은 INSERT IGNORE로 수행해
     * 동시 요청 충돌 시 트랜잭션이 rollback-only로 오염되지 않도록 한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        INSERT IGNORE INTO tb_onslf_cert_l
            (mbr_sn, prps_cd, offr_cd, offr_dlng_id, rslt_cd, idnty_dt, crt_dt)
        VALUES
            (:mbrSn, :prpsCd, :offrCd, :offrDlngId, :rsltCd, :idntyDt, :crtDt)
        """, nativeQuery = true)
    int insertIgnore(
        @Param("mbrSn") Long mbrSn,
        @Param("prpsCd") String prpsCd,
        @Param("offrCd") String offrCd,
        @Param("offrDlngId") String offrDlngId,
        @Param("rsltCd") String rsltCd,
        @Param("idntyDt") Instant idntyDt,
        @Param("crtDt") Instant crtDt
    );
}
