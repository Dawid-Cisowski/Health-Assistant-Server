package com.healthassistant.finance;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
import java.time.LocalDate;

/** Rows are inserted by {@link TransactionWriter}, which lets the database resolve duplicates atomically. */
@Entity
@Table(name = "finance_transactions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class FinanceTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private LocalDate date;

    @Column(nullable = false)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransactionKind kind;

    @Enumerated(EnumType.STRING)
    private TransactionCategory category;

    @Column(nullable = false)
    private String description;

    @Column(name = "account_id")
    private Long accountId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransactionSource source;

    @Column(name = "idempotency_key", nullable = false, updatable = false)
    private String idempotencyKey;

    @Column(name = "atm_withdrawal", nullable = false)
    private boolean atmWithdrawal;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Version
    private Long version;

    /** An ATM withdrawal only turns bank money into cash; what the cash was spent on is recorded separately. */
    boolean isSpending() {
        return kind == TransactionKind.EXPENSE && !atmWithdrawal;
    }

    void recategorize(TransactionCategory newCategory) {
        if (newCategory.kind() != kind) {
            throw new IllegalArgumentException("Category does not fit transaction kind");
        }
        this.category = newCategory;
    }
}
