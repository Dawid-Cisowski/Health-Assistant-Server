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

import java.time.Instant;

@Entity
@Table(name = "finance_accounts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class FinanceAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AccountType type;

    @Column(nullable = false)
    private String currency;

    private String institution;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Version
    private Long version;

    static FinanceAccount open(String name, AccountType type, String institution) {
        var account = new FinanceAccount();
        account.name = name;
        account.type = type;
        account.currency = FinanceInput.CURRENCY;
        account.institution = institution;
        account.active = true;
        account.createdAt = Instant.now();
        return account;
    }

    void rename(String newName) {
        this.name = newName;
    }

    void reclassify(AccountType newType) {
        this.type = newType;
    }

    void moveToInstitution(String newInstitution) {
        this.institution = newInstitution;
    }

    void activate() {
        this.active = true;
    }

    void deactivate() {
        this.active = false;
    }
}
