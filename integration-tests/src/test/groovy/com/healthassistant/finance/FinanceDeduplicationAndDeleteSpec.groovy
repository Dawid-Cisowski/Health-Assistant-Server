package com.healthassistant.finance

import spock.lang.Title

@Title("Finance: content-based deduplication, duplicate reporting, and transaction deletion")
class FinanceDeduplicationAndDeleteSpec extends BaseFinanceSpec {

    def "import skips content duplicate with a different idempotencyKey and counts it in skippedContentDuplicates"() {
        given:
        def accId = account("mBank osobiste", "PERSONAL_SPENDING")
        def first = tool("financeImportTransactions", [transactions: [
                expense("2026-12-15", 35.94, "Żabka   Z1234 DATA TRANSAKCJI: 2026-12-15", [
                        accountId: accId, idempotencyKey: "import-v1-1"])
        ]])

        when: "importing the same transaction with a different idempotencyKey, case, whitespace, and date format"
        def second = tool("financeImportTransactions", [transactions: [
                expense("2026-12-15", 35.94, "  ZABKA Z1234 15.12.2026  ", [
                        accountId: accId, idempotencyKey: "import-v2-different-key"])
        ]])

        and: "re-importing with the original idempotencyKey"
        def third = tool("financeImportTransactions", [transactions: [
                expense("2026-12-15", 35.94, "Żabka Z1234", [
                        accountId: accId, idempotencyKey: "import-v1-1"])
        ]])

        then:
        first.imported == 1
        first.skippedDuplicates == 0
        first.skippedContentDuplicates == 0

        second.imported == 0
        second.skippedDuplicates == 1
        second.skippedContentDuplicates == 1

        third.imported == 0
        third.skippedDuplicates == 1
        third.skippedContentDuplicates == 0

        tool("financeGetTransactions").totalMatching == 1
    }

    def "import handles account numbers redacted differently when matching content duplicates"() {
        given:
        def accId = account("mBank firmowe", "BUSINESS")
        importAll(expense("2026-12-10", 500, "PRZELEW 61 1090 1014 0000 0712 1981 2874 CZYNSZ", [
                accountId: accId, idempotencyKey: "rent-1"]))

        when: "a second import omits the account number altogether and uses a new key"
        def result = tool("financeImportTransactions", [transactions: [
                expense("2026-12-10", 500, "przelew czynsz", [
                        accountId: accId, idempotencyKey: "rent-2"])
        ]])

        then:
        result.imported == 0
        result.skippedDuplicates == 1
        result.skippedContentDuplicates == 1
        tool("financeGetTransactions").totalMatching == 1
    }

    def "importing two identical payments on the same day adds only the surplus over existing rows"() {
        given: "one coffee purchase for 19.00 already stored under an older key"
        def accId = account("mBank osobiste", "PERSONAL_SPENDING")
        importAll(expense("2026-12-12", 19.00, "KAWIARNIA", [accountId: accId, idempotencyKey: "old-coffee-1"]))

        when: "an import arrives with two identical 19.00 payments under new keys"
        def secondImport = tool("financeImportTransactions", [transactions: [
                expense("2026-12-12", 19.00, "KAWIARNIA", [accountId: accId, idempotencyKey: "new-coffee-1"]),
                expense("2026-12-12", 19.00, "KAWIARNIA", [accountId: accId, idempotencyKey: "new-coffee-2"])
        ]])

        and: "the same two identical payments are imported again under yet another set of keys"
        def thirdImport = tool("financeImportTransactions", [transactions: [
                expense("2026-12-12", 19.00, "KAWIARNIA", [accountId: accId, idempotencyKey: "retry-coffee-1"]),
                expense("2026-12-12", 19.00, "KAWIARNIA", [accountId: accId, idempotencyKey: "retry-coffee-2"])
        ]])

        then: "the second import adds only the 1 missing copy"
        secondImport.imported == 1
        secondImport.skippedDuplicates == 1
        secondImport.skippedContentDuplicates == 1

        and: "the third import adds 0 copies"
        thirdImport.imported == 0
        thirdImport.skippedDuplicates == 2
        thirdImport.skippedContentDuplicates == 2

        and: "exactly 2 legitimate payments are stored"
        tool("financeGetTransactions").totalMatching == 2
    }

    def "two identical payments in a fresh import are both stored"() {
        given:
        def accId = account("mBank osobiste", "PERSONAL_SPENDING")

        when:
        def result = tool("financeImportTransactions", [transactions: [
                expense("2026-12-18", 19.00, "PIEKARNIA", [accountId: accId, idempotencyKey: "bakery-1"]),
                expense("2026-12-18", 19.00, "PIEKARNIA", [accountId: accId, idempotencyKey: "bakery-2"])
        ]])

        then:
        result.imported == 2
        result.skippedDuplicates == 0
        result.skippedContentDuplicates == 0
        tool("financeGetTransactions").totalMatching == 2
    }

    def "transactions differing by accountId, date, amount, or kind are not treated as content duplicates"() {
        given:
        def acc1 = account("mBank osobiste", "PERSONAL_SPENDING")
        def acc2 = account("mBank firmowe", "BUSINESS")
        importAll(expense("2026-12-15", 50.00, "LIDL", [accountId: acc1, idempotencyKey: "base-1"]))

        when:
        def result = tool("financeImportTransactions", [transactions: [
                expense("2026-12-15", 50.00, "LIDL", [accountId: acc2, idempotencyKey: "diff-acc"]),
                expense("2026-12-16", 50.00, "LIDL", [accountId: acc1, idempotencyKey: "diff-date"]),
                expense("2026-12-15", 50.01, "LIDL", [accountId: acc1, idempotencyKey: "diff-amount"]),
                expense("2026-12-15", 50.00, "LIDL", [accountId: acc1, kind: "INCOME", category: "REFUND", idempotencyKey: "diff-kind"])
        ]])

        then:
        result.imported == 4
        result.skippedDuplicates == 0
        result.skippedContentDuplicates == 0
        tool("financeGetTransactions").totalMatching == 5
    }

    def "financeFindDuplicateTransactions reports duplicate groups with oldest suggestedKeepId and omits singletons"() {
        given: "existing duplicates already in DB (as from pre-dedup imports) plus singletons and another account/month"
        def accMain = account("mBank osobiste", "PERSONAL_SPENDING")
        def accBiz = account("mBank firmowe", "BUSINESS")

        // Duplicate group on accMain (3 copies with distinct created_at timestamps and slightly different description formatting)
        def keepId = insertRawTransaction("2026-12-05", 120.50, "EXPENSE", "FOOD_AND_DRINKS",
                "Lidl Kraków 2026-12-05", accMain, "MBANK_PDF", "old-lidl-1", "2026-12-10T10:00:00Z")
        def dupId1 = insertRawTransaction("2026-12-05", 120.50, "EXPENSE", "FOOD_AND_DRINKS",
                "  LIDL KRAKOW 05.12.2026 ", accMain, "MBANK_CSV", "new-lidl-2", "2026-12-31T08:00:00Z")
        def dupId2 = insertRawTransaction("2026-12-05", 120.50, "EXPENSE", "FOOD_AND_DRINKS",
                "LIDL KRAKÓW", accMain, "MBANK_PDF", "new-lidl-3", "2026-12-31T09:00:00Z")

        // Singleton on accMain (must NOT be returned)
        insertRawTransaction("2026-12-06", 45.00, "EXPENSE", "TRANSPORT",
                "ORLEN", accMain, "MBANK_PDF", "single-orlen", "2026-12-10T10:00:00Z")

        // Duplicate group on accBiz
        def bizKeep = insertRawTransaction("2026-12-12", 400.00, "EXPENSE", "BUSINESS",
                "GOOGLE CLOUD EMEA", accBiz, "MBANK_PDF", "biz-old-1", "2026-12-15T10:00:00Z")
        def bizDup = insertRawTransaction("2026-12-12", 400.00, "EXPENSE", "BUSINESS",
                "GOOGLE CLOUD EMEA DATA TRANSAKCJI: 2026-12-12", accBiz, "MBANK_PDF", "biz-new-2", "2026-12-31T10:00:00Z")

        // Duplicate in November (must NOT appear in 2026-12 report)
        insertRawTransaction("2026-11-20", 30.00, "EXPENSE", "OTHER", "NOV SHOP", accMain, "MBANK_PDF", "nov-1", "2026-11-21T10:00:00Z")
        insertRawTransaction("2026-11-20", 30.00, "EXPENSE", "OTHER", "NOV SHOP", accMain, "MBANK_PDF", "nov-2", "2026-11-22T10:00:00Z")

        when: "requesting the full December report"
        def allReport = tool("financeFindDuplicateTransactions", [month: "2026-12"])

        and: "filtering by accMain only"
        def filteredReport = tool("financeFindDuplicateTransactions", [month: "2026-12", accountId: accMain])

        then: "full December report returns both duplicate groups and omits singletons and November"
        allReport.month == "2026-12"
        allReport.accountId == null
        allReport.duplicateGroupCount == 2
        allReport.suggestedDeleteCount == 3
        allReport.groups.size() == 2

        with(allReport.groups[0]) {
            accountId == accMain
            date == "2026-12-05"
            amount == 120.50
            kind == "EXPENSE"
            normalizedDescription == "LIDL KRAKOW"
            count == 3
            suggestedKeepId == keepId
            suggestedDeleteIds == [dupId1, dupId2]
            transactions.size() == 3
            transactions*.id == [keepId, dupId1, dupId2]
            transactions*.idempotencyKey == ["old-lidl-1", "new-lidl-2", "new-lidl-3"]
            transactions.every { it.description != null && it.category == "FOOD_AND_DRINKS" && it.source != null && it.createdAt != null }
        }

        with(allReport.groups[1]) {
            accountId == accBiz
            suggestedKeepId == bizKeep
            suggestedDeleteIds == [bizDup]
        }

        and: "filtered report returns only accMain's duplicate group"
        filteredReport.accountId == accMain
        filteredReport.duplicateGroupCount == 1
        filteredReport.suggestedDeleteCount == 2
        filteredReport.groups[0].suggestedKeepId == keepId
    }

    def "financeDeleteTransactions deletes suggested duplicates, reports missing ids, fixes monthly summary, and leaves snapshots/positions intact"() {
        given: "accounts, snapshot, investment position, and duplicated December transactions"
        def accSpending = account("mBank osobiste", "PERSONAL_SPENDING")
        def accIke = account("IKE", "IKE")
        tool("financeRecordMonthlySnapshot", [month: "2026-12", balances: [
                [accountId: accSpending, balance: 15000],
                [accountId: accIke, balance: 50000, contributions: 1000]
        ]])
        tool("financeRecordPositions", [accountId: accIke, month: "2026-12", positions: [
                [ticker: "CSPX.UK", instrumentName: "Core S&P 500", category: "ETF",
                 volume: 10, valuePln: 25000, netProfitPln: 3000]
        ]])

        def keepId = insertRawTransaction("2026-12-03", 200.00, "EXPENSE", "FOOD_AND_DRINKS",
                "LIDL", accSpending, "MBANK_PDF", "dec-1", "2026-12-05T10:00:00Z")
        def dupId = insertRawTransaction("2026-12-03", 200.00, "EXPENSE", "FOOD_AND_DRINKS",
                "LIDL", accSpending, "MBANK_PDF", "dec-1-dup", "2026-12-31T10:00:00Z")
        insertRawTransaction("2026-12-10", 100.00, "EXPENSE", "TRANSPORT",
                "ORLEN", accSpending, "MBANK_PDF", "dec-2", "2026-12-11T10:00:00Z")

        when: "we inspect duplicates and delete suggestedDeleteIds along with a non-existent id"
        def reportBefore = tool("financeFindDuplicateTransactions", [month: "2026-12"])
        def idsToDelete = reportBefore.groups.collectMany { it.suggestedDeleteIds } + [999999L]
        def deleted = tool("financeDeleteTransactions", [
                transactionIds: idsToDelete,
                reason: "Duplikaty importu grudniowych wyciągów 2026-12-31"
        ])

        and: "we re-import the same statement under brand-new keys"
        def reimport = tool("financeImportTransactions", [transactions: [
                expense("2026-12-03", 200.00, "LIDL", [accountId: accSpending, idempotencyKey: "reimport-1"]),
                expense("2026-12-10", 100.00, "ORLEN", [accountId: accSpending, idempotencyKey: "reimport-2"])
        ]])

        then: "only the duplicate was deleted and the missing id was reported without error"
        deleted == [deleted: 1, notFound: [999999]]

        and: "the kept transaction remains and no duplicates are reported"
        tool("financeFindDuplicateTransactions", [month: "2026-12"]).duplicateGroupCount == 0
        def remainingIds = tool("financeGetTransactions").transactions*.id.collect { it as long }
        remainingIds.contains(keepId)
        !remainingIds.contains(dupId)

        and: "monthly summary reflects deduplicated totals (2 transactions, 300.00 expenses)"
        def summary = tool("financeGetMonthlySummary", [month: "2026-12"])
        summary.transactionCount == 2
        summary.expenses.total == 300.00

        and: "re-importing the statement adds nothing"
        reimport.imported == 0
        reimport.skippedDuplicates == 2
        reimport.skippedContentDuplicates == 2

        and: "snapshots and investment positions are untouched"
        tool("financeGetNetWorth").netWorth == 65000.00
        tool("financeGetPositions", [accountId: accIke, month: "2026-12"]).accounts[0].positions.size() == 1
    }

    def "financeDeleteTransactions validates reason, empty list, invalid ids, and max 500 limit"() {
        given:
        def accId = account("mBank osobiste", "PERSONAL_SPENDING")
        importAll(expense("2026-12-01", 10, "LIDL", [accountId: accId, idempotencyKey: "k-1"]))
        def existingId = tool("financeGetTransactions").transactions[0].id as long
        def overLimit = (1L..501L).toList()

        expect:
        tool("financeDeleteTransactions", [transactionIds: [existingId], reason: "   "]).error.contains("reason is required")
        tool("financeDeleteTransactions", [transactionIds: [], reason: "test"]).error.contains("cannot be empty")
        tool("financeDeleteTransactions", [transactionIds: [0], reason: "test"]).error.contains("positive")
        tool("financeDeleteTransactions", [transactionIds: overLimit, reason: "test"]).error.contains("at most 500")
        tool("financeGetTransactions").totalMatching == 1
    }

    def "financeFindDuplicateTransactions validates month and accountId"() {
        expect:
        tool("financeFindDuplicateTransactions", [month: "2026-13"]).error.contains("YYYY-MM")
        tool("financeFindDuplicateTransactions", [month: "2026-12", accountId: 999]).error.contains("Account 999 does not exist")
    }

    private long insertRawTransaction(String date, BigDecimal amount, String kind, String category,
                                      String description, Long accountId, String source,
                                      String idempotencyKey, String createdAtIso) {
        return jdbcTemplate.queryForObject(
                """INSERT INTO finance_transactions
                    (date, amount, kind, category, description, account_id, source, idempotency_key, atm_withdrawal, created_at)
                   VALUES (?::date, ?, ?, ?, ?, ?, ?, ?, FALSE, ?::timestamptz)
                   RETURNING id""",
                Long,
                date, amount, kind, category, description, accountId, source, idempotencyKey, createdAtIso)
    }
}
