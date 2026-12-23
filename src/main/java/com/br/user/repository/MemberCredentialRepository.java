package com.br.user.repository;

import com.br.user.entity.CredentialType;
import com.br.user.entity.MemberCredential;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MemberCredentialRepository extends JpaRepository<MemberCredential, Long> {

    Optional<MemberCredential> findByLgnId(String lgnId);

    Optional<MemberCredential> findByCertTypeCdAndLgnId(CredentialType certTypeCd, String lgnId);

    Optional<MemberCredential> findByMbrSnAndCertTypeCd(Long mbrSn, CredentialType certTypeCd);

    void deleteByMbrSn(Long mbrSn);

    /**
     * 로그인 성공 시 해당 인증 수단 행의 최종 로그인 시각(last_lgn_dt)과 수정 시각을 갱신한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        update MemberCredential c
           set c.lastLgnDt = :now,
               c.mdfcnDt = :now
         where c.sn = :sn
        """)
    int updateLastLoginAt(@Param("sn") Long sn, @Param("now") Instant now);
}
