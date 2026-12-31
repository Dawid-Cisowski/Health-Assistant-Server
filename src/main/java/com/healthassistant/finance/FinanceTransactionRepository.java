package com.healthassistant.finance;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

interface FinanceTransactionRepository
        extends JpaRepository<FinanceTransaction, Long>, JpaSpecificationExecutor<FinanceTransaction> {

    Optional<FinanceTransaction> findByIdempotencyKey(String idempotencyKey);

    @Query("SELECT t.idempotencyKey FROM FinanceTransaction t WHERE t.idempotencyKey IN :keys")
    Set<String> findExistingIdempotencyKeys(Collection<String> keys);

    List<FinanceTransaction> findByDateBetween(LocalDate from, LocalDate to);

    List<FinanceTransaction> findByAccountIdAndDateBetween(Long accountId, LocalDate from, LocalDate to);

    List<FinanceTransaction> findByDateIn(Collection<LocalDate> dates);

    @Query("SELECT t.id FROM FinanceTransaction t WHERE t.id IN :ids")
    Set<Long> findExistingIds(Collection<Long> ids);

    @Modifying
    @Query("DELETE FROM FinanceTransaction t WHERE t.id IN :ids")
    int deleteAllByIdIn(Collection<Long> ids);

    List<FinanceTransaction> findByKindAndAtmWithdrawalFalseAndDateGreaterThanEqual(TransactionKind kind, LocalDate from);

    List<FinanceTransaction> findByCategoryInAndAtmWithdrawalFalseAndDateBetween(
            Collection<TransactionCategory> categories, LocalDate from, LocalDate to);

    @Query("SELECT MAX(t.date) FROM FinanceTransaction t WHERE t.source IN :sources")
    Optional<LocalDate> findLastDateFrom(Collection<TransactionSource> sources);

    @Query("""
            SELECT new com.healthassistant.finance.MonthlyCategoryTotal(
                YEAR(t.date), MONTH(t.date), t.category, SUM(t.amount))
            FROM FinanceTransaction t
            WHERE t.kind = :kind AND t.atmWithdrawal = FALSE AND t.date BETWEEN :from AND :to
            GROUP BY YEAR(t.date), MONTH(t.date), t.category
            """)
    List<MonthlyCategoryTotal> sumByMonthAndCategory(TransactionKind kind, LocalDate from, LocalDate to);

    /** Change of the cash in hand: ATM withdrawals and cash income minus everything paid in cash. */
    @Query("""
            SELECT COALESCE(SUM(CASE
                WHEN t.atmWithdrawal = TRUE THEN t.amount
                WHEN t.kind = com.healthassistant.finance.TransactionKind.EXPENSE THEN -t.amount
                WHEN t.kind = com.healthassistant.finance.TransactionKind.INCOME THEN t.amount
                ELSE 0 END), 0)
            FROM FinanceTransaction t
            WHERE (t.atmWithdrawal = TRUE
                   OR t.source = com.healthassistant.finance.TransactionSource.CASH
                   OR t.accountId IN (SELECT a.id FROM FinanceAccount a
                                      WHERE a.type = com.healthassistant.finance.AccountType.CASH))
              AND t.date BETWEEN :from AND :to
            """)
    BigDecimal sumCashFlow(LocalDate from, LocalDate to);
}
