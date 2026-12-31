package com.healthassistant.finance

import spock.lang.Specification
import spock.lang.Title

import java.time.LocalDate

@Title("FinanceText & TransactionContentKey - shared description normalization for deduplication")
class FinanceTextDedupSpec extends Specification {

    def "normalizes '#raw' to '#expected'"() {
        expect:
        FinanceText.normalizeForDeduplication(raw) == expected

        where:
        raw                                                                 || expected
        "  Lidl   sp. z o.o.  Kraków  "                                     || "LIDL SP. Z O.O. KRAKOW"
        "Żabka\tZ1234\nKraków"                                              || "ZABKA Z1234 KRAKOW"
        "PRZELEW 61 1090 1014 0000 0712 1981 2874 CZYNSZ"                   || "PRZELEW CZYNSZ"
        "PRZELEW PL61109010140000071219812874 CZYNSZ"                       || "PRZELEW CZYNSZ"
        "PRZELEW [numer usunięty] CZYNSZ"                                   || "PRZELEW CZYNSZ"
        "KARTA 4111 1111 1111 1111 SKLEP 12345"                             || "KARTA SKLEP 12345"
        "LIDL KRAKOW DATA TRANSAKCJI: 2026-12-15"                           || "LIDL KRAKOW"
        "LIDL KRAKOW Data operacji 15.12.2026"                              || "LIDL KRAKOW"
        "LIDL KRAKOW 2026-12-15"                                            || "LIDL KRAKOW"
        "LIDL KRAKOW 15/12/2026"                                            || "LIDL KRAKOW"
        "LIDL KRAKOW 15-12-2026"                                            || "LIDL KRAKOW"
        "LIDL KRAKOW 2026.12.15"                                            || "LIDL KRAKOW"
        "BP KRAKOW 30-001 Z1234"                                            || "BP KRAKOW 30-001 Z1234"
    }

    def "TransactionContentKey treats 19.0 and 19.00 as equal and uses shared description normalization"() {
        given:
        def tx1 = new NewTransaction(LocalDate.of(2026, 12, 15), new BigDecimal("19.0"), TransactionKind.EXPENSE,
                TransactionCategory.FOOD_AND_DRINKS, "  Żabka Z1234 DATA TRANSAKCJI: 2026-12-15 ", 4L,
                TransactionSource.MBANK_PDF, "k1")
        def tx2 = new NewTransaction(LocalDate.of(2026, 12, 15), new BigDecimal("19.00"), TransactionKind.EXPENSE,
                TransactionCategory.OTHER, "ZABKA Z1234 15.12.2026", 4L,
                TransactionSource.MBANK_CSV, "k2")
        def txOtherAccount = new NewTransaction(LocalDate.of(2026, 12, 15), new BigDecimal("19.00"), TransactionKind.EXPENSE,
                TransactionCategory.FOOD_AND_DRINKS, "ZABKA Z1234", 5L,
                TransactionSource.MBANK_PDF, "k3")
        def txNullAccount = new NewTransaction(LocalDate.of(2026, 12, 15), new BigDecimal("19.00"), TransactionKind.EXPENSE,
                TransactionCategory.FOOD_AND_DRINKS, "ZABKA Z1234", null,
                TransactionSource.MBANK_PDF, "k4")

        expect:
        TransactionContentKey.of(tx1) == TransactionContentKey.of(tx2)
        TransactionContentKey.of(tx1).hashCode() == TransactionContentKey.of(tx2).hashCode()
        TransactionContentKey.of(tx1) != TransactionContentKey.of(txOtherAccount)
        TransactionContentKey.of(tx1) != TransactionContentKey.of(txNullAccount)
    }
}
