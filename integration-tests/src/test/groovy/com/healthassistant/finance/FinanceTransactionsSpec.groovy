package com.healthassistant.finance

import spock.lang.Title

import java.time.LocalDate

@Title("Finance: import, single expenses and listing")
class FinanceTransactionsSpec extends BaseFinanceSpec {

    static final SPEC_RECORD = [
            date: "2026-12-01", amount: 35.94, kind: "EXPENSE", category: "FOOD_AND_DRINKS", description: "LIDL",
            idempotencyKey: "mbank-2026-12-01-35.94-lidl-1", source: "MBANK_PDF"]

    def "the record prepared by the agent is imported unchanged"() {
        when:
        def result = tool("financeImportTransactions", [transactions: [SPEC_RECORD]])

        then:
        result == [received: 1, imported: 1, skippedDuplicates: 0, skippedContentDuplicates: 0, failed: 0, errors: []]
        with(tool("financeGetTransactions").transactions[0]) {
            date == "2026-12-01"
            amount == 35.94
            kind == "EXPENSE"
            category == "FOOD_AND_DRINKS"
            description == "LIDL"
            source == "MBANK_PDF"
        }
        jdbcTemplate.queryForObject("SELECT idempotency_key FROM finance_transactions", String) == SPEC_RECORD.idempotencyKey
    }

    def "a yearly export of 1400 items goes through in batches and a repeated import adds nothing"() {
        given:
        def export = (0..<1400).collect {
            expense(LocalDate.of(2025, 1, 1).plusDays(it % 365).toString(), 10 + it / 100, "SKLEP ${it}")
        }

        when:
        def first = export.collate(500).collect { tool("financeImportTransactions", [transactions: it]) }
        def second = export.collate(500).collect { tool("financeImportTransactions", [transactions: it]) }

        then:
        first*.imported.sum() == 1400
        first*.failed.sum() == 0
        second*.imported.sum() == 0
        second*.skippedDuplicates.sum() == 1400
        tool("financeGetTransactions", [limit: 1]).totalMatching == 1400
    }

    def "more than 500 items are rejected as a whole"() {
        given:
        def tooMany = (0..500).collect { expense("2025-01-01", 1, "SKLEP ${it}") }

        expect:
        tool("financeImportTransactions", [transactions: tooMany]).error.contains("at most 500")
        tool("financeGetTransactions").totalMatching == 0
    }

    def "one invalid item does not stop the others: #reason"() {
        when:
        def result = tool("financeImportTransactions",
                [transactions: [expense("2025-03-01", 10, "A"), expense("2025-03-02", 20, "B", broken),
                                expense("2025-03-03", 30, "C")]])

        then:
        result.imported == 2
        result.failed == 1
        result.errors[0].index == 1
        result.errors[0].error.contains(message)

        where:
        reason                 | broken                                  || message
        "zero amount"          | [amount: 0]                             || "must be positive"
        "negative amount"      | [amount: -5]                            || "must be positive"
        "text amount"          | [amount: "abc"]                         || "expected a number"
        "three decimals"       | [amount: 1.234]                         || "at most 2 decimal places"
        "huge amount"          | [amount: 99999999999]                   || "too large"
        "bad date"             | [date: "2025-02-30"]                    || "YYYY-MM-DD"
        "future date"          | [date: "2999-01-01"]                    || "future"
        "unknown kind"         | [kind: "GIFT"]                          || "allowed values: EXPENSE"
        "unknown category"     | [category: "FOOD"]                      || "allowed values: FOOD_AND_DRINKS"
        "category of income"   | [category: "SALARY"]                    || "does not fit kind EXPENSE"
        "category on transfer" | [kind: "TRANSFER", category: "SALARY"]  || "TRANSFER has no category"
        "no description"       | [description: ""]                       || "description is required"
        "no key"               | [idempotencyKey: null]                  || "idempotencyKey is required"
        "account number key"   | [idempotencyKey: "x-61109010140000071219812874"] || "bank account number"
        "unknown source"       | [source: "ING"]                         || "allowed values: MBANK_PDF"
        "unknown account"      | [accountId: 999]                        || "Account 999 does not exist"
    }

    def "a key repeated within one batch is stored once"() {
        when:
        def result = tool("financeImportTransactions", [transactions: [SPEC_RECORD, SPEC_RECORD]])

        then:
        result.imported == 1
        result.skippedDuplicates == 1
    }

    def "account and card numbers are removed from descriptions"() {
        when:
        importAll(expense("2025-03-01", 100, "PRZELEW 61 1090 1014 0000 0712 1981 2874 CZYNSZ", [idempotencyKey: "k1"]),
                expense("2025-03-02", 100, "KARTA 4111 1111 1111 1111 SKLEP 12345", [idempotencyKey: "k2"]))

        then:
        tool("financeGetTransactions").transactions*.description ==
                ["KARTA [numer usunięty] SKLEP 12345", "PRZELEW [numer usunięty] CZYNSZ"]
    }

    def "'#description' without a category becomes #expected"() {
        when:
        importAll(expense("2025-03-01", 10, description, [category: category]))

        then:
        tool("financeGetTransactions").transactions[0].category == expected

        where:
        description               | category    || expected
        "Lidl sp. z o.o. Kraków"  | null        || "FOOD_AND_DRINKS"
        "ZABKA Z1234"             | "OTHER"     || "FOOD_AND_DRINKS"
        "Żabka nano"              | "OTHER"     || "FOOD_AND_DRINKS"
        "BP KRAKOW 12"            | "OTHER"     || "TRANSPORT"
        "HOTEL SMOLEŃSK"          | "OTHER"     || "OTHER"
        "GOOGLE CLOUD EMEA"       | "OTHER"     || "BUSINESS"
        "GOOGLE PLAY APPS"        | "OTHER"     || "SUBSCRIPTIONS"
        "LIDL"                    | "SHOPPING"  || "SHOPPING"
        "NIEZNANY SKLEP"          | null        || "OTHER"
    }

    def "income and transfers get their own defaults"() {
        when:
        importAll(expense("2025-03-02", 10, "PRZELEW PRZYCHODZACY", [kind: "INCOME", category: "OTHER"]),
                expense("2025-03-01", 10, "NA OSZCZEDNOSCIOWE", [kind: "TRANSFER", category: null]))

        then:
        tool("financeGetTransactions").transactions*.category == ["OTHER_INCOME", null]
    }

    def "a cash expense is recorded and a retry with the same key changes nothing"() {
        given:
        def arguments = [date: "2025-03-01", amount: 250.5, description: "Mechanik", category: "TRANSPORT",
                         source: "CASH", idempotencyKey: "cash-1"]

        when:
        def first = tool("financeRecordExpense", arguments)
        def second = tool("financeRecordExpense", arguments)

        then:
        first.created
        first.transaction.source == "CASH"
        first.transaction.amount == 250.5
        !second.created
        second.transaction.id == first.transaction.id
    }

    def "a single expense defaults to MANUAL and may repeat without a key"() {
        given:
        def arguments = [date: "2025-03-01", amount: 12, description: "LIDL"]

        when:
        def recorded = (1..2).collect { tool("financeRecordExpense", arguments) }

        then:
        recorded*.created == [true, true]
        recorded*.transaction*.source == ["MANUAL", "MANUAL"]
        recorded*.transaction*.category == ["FOOD_AND_DRINKS", "FOOD_AND_DRINKS"]
        tool("financeRecordExpense", arguments + [source: "MBANK_PDF"]).error.contains("MANUAL or CASH")
    }

    def "transactions are filtered by date, category, account, kind and limit"() {
        given:
        def id = account("mBank osobiste", "PERSONAL_SPENDING")
        importAll(expense("2025-03-01", 1, "LIDL"), expense("2025-03-31", 2, "ORLEN", [accountId: id]),
                expense("2025-04-01", 3, "LIDL 2"),
                expense("2025-03-15", 4, "FAKTURA", [kind: "INCOME", category: "BUSINESS_INCOME"]))

        expect:
        tool("financeGetTransactions", filters).transactions*.amount.collect { it as int } == expected

        where:
        filters                                      || expected
        [:]                                          || [3, 2, 4, 1]
        [from: "2025-03-01", to: "2025-03-31"]       || [2, 4, 1]
        [category: "FOOD_AND_DRINKS"]                || [3, 1]
        [accountId: 1]                               || [2]
        [kind: "INCOME"]                             || [4]
        [limit: 2]                                   || [3, 2]
    }

    def "invalid filters are explained"() {
        expect:
        tool("financeGetTransactions", [from: "2025-04-01", to: "2025-03-01"]).error.contains("after")
        tool("financeGetTransactions", [limit: 501]).error.contains("between 1 and 500")
        tool("financeGetTransactions", [accountId: 77]).error.contains("does not exist")
    }
}
