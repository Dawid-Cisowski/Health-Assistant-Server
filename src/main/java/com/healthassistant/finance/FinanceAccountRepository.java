package com.healthassistant.finance;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Optional;

interface FinanceAccountRepository extends JpaRepository<FinanceAccount, Long> {

    Optional<FinanceAccount> findByNameIgnoreCase(String name);

    /** Serializes changes that replace a whole set of rows of one account. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<FinanceAccount> findLockedById(Long id);

    List<FinanceAccount> findAllByOrderByIdAsc();
}
