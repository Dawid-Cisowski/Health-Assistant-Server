package com.healthassistant.finance;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

interface BalanceSnapshotRepository extends JpaRepository<BalanceSnapshot, Long> {

    List<BalanceSnapshot> findByMonth(String month);

    Optional<BalanceSnapshot> findByAccountIdAndMonth(Long accountId, String month);
}
