package com.healthassistant.finance;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

interface BalanceSnapshotRepository extends JpaRepository<BalanceSnapshot, Long> {

    List<BalanceSnapshot> findByMonth(String month);
}
