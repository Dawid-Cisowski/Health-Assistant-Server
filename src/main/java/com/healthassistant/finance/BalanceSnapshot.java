package com.healthassistant.finance;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;

@Entity
@Table(name = "finance_balance_snapshots")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class BalanceSnapshot {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "account_id", nullable = false, updatable = false)
    private Long accountId;

    @Column(nullable = false, updatable = false)
    private String month;

    @Column(nullable = false)
    private BigDecimal balance;

    private BigDecimal contributions;

    private String note;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Version
    private Long version;

    static BalanceSnapshot record(Long accountId, YearMonth month, BigDecimal balance, BigDecimal contributions,
                                  String note) {
        var snapshot = new BalanceSnapshot();
        snapshot.accountId = accountId;
        snapshot.month = month.toString();
        snapshot.createdAt = Instant.now();
        snapshot.correct(balance, contributions, note);
        return snapshot;
    }

    final void correct(BigDecimal newBalance, BigDecimal newContributions, String newNote) {
        this.balance = newBalance;
        this.contributions = newContributions;
        this.note = newNote;
    }

    YearMonth yearMonth() {
        return YearMonth.parse(month);
    }
}
