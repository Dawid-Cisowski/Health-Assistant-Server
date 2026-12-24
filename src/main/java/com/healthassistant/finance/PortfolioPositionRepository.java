package com.healthassistant.finance;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

interface PortfolioPositionRepository extends JpaRepository<PortfolioPosition, Long> {

    List<PortfolioPosition> findByMonth(String month);

    List<PortfolioPosition> findByAccountIdAndMonth(Long accountId, String month);

    @Query("SELECT MAX(p.month) FROM PortfolioPosition p")
    Optional<String> findLatestMonth();

    @Query("SELECT MAX(p.month) FROM PortfolioPosition p WHERE p.accountId = :accountId")
    Optional<String> findLatestMonthOf(Long accountId);

    /** A bulk statement on purpose: Hibernate would run entity deletes after the inserts that replace them. */
    @Modifying
    @Query("DELETE FROM PortfolioPosition p WHERE p.accountId = :accountId AND p.month = :month")
    int deleteMonth(Long accountId, String month);
}
