package com.healthassistant.finance;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

interface FinanceAccountRepository extends JpaRepository<FinanceAccount, Long> {

    Optional<FinanceAccount> findByNameIgnoreCase(String name);

    List<FinanceAccount> findAllByOrderByIdAsc();
}
