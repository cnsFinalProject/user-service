package com.br.user.repository;

import com.br.user.entity.MemberCredential;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MemberCredentialRepository extends JpaRepository<MemberCredential, Long> {

    Optional<MemberCredential> findByLgnId(String lgnId);
}
