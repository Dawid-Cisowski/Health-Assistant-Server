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
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;

/** One purchase lot held on an investment account at the end of a month. Never edited: a new import replaces the month. */
@Entity
@Table(name = "finance_positions")
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
class PortfolioPosition {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "account_id", nullable = false, updatable = false)
    private Long accountId;

    @Column(nullable = false, updatable = false)
    private String month;

    @Column(nullable = false)
    private String ticker;

    @Column(name = "instrument_name", nullable = false)
    private String instrumentName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PositionCategory category;

    /** The broker's identifier of the lot, null when the export has none. */
    @Column(name = "position_id")
    private String positionId;

    @Column(name = "open_time")
    private Instant openTime;

    @Column(nullable = false)
    private BigDecimal volume;

    @Column(name = "value_pln", nullable = false)
    private BigDecimal valuePln;

    @Column(name = "current_price")
    private BigDecimal currentPrice;

    @Column(name = "open_price")
    private BigDecimal openPrice;

    @Column(name = "net_profit_pln", nullable = false)
    private BigDecimal netProfitPln;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;
}
