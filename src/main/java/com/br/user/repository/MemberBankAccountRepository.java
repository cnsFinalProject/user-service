package com.br.user.repository;

import com.br.user.entity.MemberBankAccount;
import com.br.user.entity.MemberBankAccountStatus;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MemberBankAccountRepository extends JpaRepository<MemberBankAccount, Long> {

    Optional<MemberBankAccount> findByMbrSnAndRprsYnTrueAndSttsCd(Long mbrSn, MemberBankAccountStatus sttsCd);

    boolean existsByMbrSnAndRprsYnTrueAndSttsCd(Long mbrSn, MemberBankAccountStatus sttsCd);
}
