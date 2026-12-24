package com.healthassistant.finance

import spock.lang.Title

@Title("Finance: monthly summary, trends and cash")
class FinanceSummarySpec extends BaseFinanceSpec {

    def "one call returns everything needed for the monthly review"() {
        given:
        def personal = account("mBank", "PERSONAL_SPENDING")
        importAll(expense("2025-01-10", 100, "LIDL"), expense("2025-01-11", 50, "NETFLIX"),
                expense("2025-02-01", 150, "LIDL"), expense("2025-02-01", 30.50, "ORLEN"),
                expense("2025-02-02", 20, "BIEDRONKA"),
                expense("2025-02-03", 5000, "FAKTURA", [kind: "INCOME", category: "BUSINESS_INCOME"]),
                expense("2025-02-04", 700, "NA OSZCZEDNOSCIOWE", [kind: "TRANSFER", category: null]),
                expense("2025-02-05", 400, "WYPŁATA W BANKOMACIE KRAKÓW"))
        tool("financeRecordExpense", [date: "2025-02-06", amount: 90, description: "Fryzjer", source: "CASH"])
        tool("financeRecordMonthlySnapshot", [month: "2025-02", balances: [[accountId: personal, balance: 1234.56]]])

        when:
        def summary = tool("financeGetMonthlySummary", [month: "2025-02"])

        then: "transfers and ATM withdrawals are not expenses, cash spending is"
        summary.expenses.total == 290.50
        summary.expenses.count == 4
        summary.expenses.previousMonthTotal == 150
        summary.expenses.change == 140.50
        summary.expenses.changePercent == 93.67
        summary.ownTransfers == 700
        summary.transactionCount == 7
        !summary.monthInProgress

        and: "categories are compared, including one without expenses this month"
        summary.expenses.byCategory*.category == ["FOOD_AND_DRINKS", "OTHER", "TRANSPORT", "SUBSCRIPTIONS"]
        with(summary.expenses.byCategory[0]) {
            total == 170
            count == 2
            sharePercent == 58.52
            previousMonthTotal == 100
            change == 70
            changePercent == 70
        }
        summary.expenses.byCategory[2].changePercent == null
        summary.expenses.byCategory[3].total == 0
        summary.expenses.byCategory[3].changePercent == -100

        and:
        summary.income.total == 5000
        summary.incomeMinusExpenses == 4709.50
        summary.topExpenses*.description == ["LIDL", "Fryzjer", "ORLEN", "BIEDRONKA"]
        summary.medianDailyExpenses == 0

        and:
        summary.cash.withdrawnFromAtm == 400
        summary.cash.spentInCash == 90
        summary.cash.balance == 310
        summary.cash.balanceEstimated

        and:
        summary.netWorth.netWorth == 1234.56
        summary.netWorth.accounts*.name == ["mBank"]
        summary.netWorthNote == null
    }

    def "top expenses are limited to 10 and the median covers every day of the month"() {
        given:
        importAll(*(1..28).collect { expense(String.format("2025-02-%02d", it), it * 10, "SKLEP ${it}") })

        when:
        def summary = tool("financeGetMonthlySummary", [month: "2025-02"])

        then:
        summary.topExpenses*.amount.collect { it as int } == (28..19).collect { it * 10 }
        summary.medianDailyExpenses == 145
        summary.netWorth == null
        summary.netWorthNote.contains("financeRecordMonthlySnapshot")
    }

    def "an empty month gives zeros instead of an error"() {
        when:
        def summary = tool("financeGetMonthlySummary", [month: "2024-05"])

        then:
        summary.transactionCount == 0
        summary.expenses.total == 0
        summary.expenses.byCategory == []
        tool("financeGetMonthlySummary", [month: "maj"]).error.contains("YYYY-MM")
    }

    def "counted cash replaces the estimate and later movements build on it"() {
        given:
        def wallet = account("Portfel", "CASH")
        importAll(expense("2025-01-05", 1000, "WYPLATA GOTOWKI", [kind: "TRANSFER", category: null]),
                expense("2025-02-05", 200, "WYPŁATA Z BANKOMATU"))
        tool("financeRecordMonthlySnapshot", [month: "2025-01", balances: [[accountId: wallet, balance: 300]]])
        tool("financeRecordExpense", [date: "2025-02-06", amount: 50, description: "Targ", accountId: wallet])

        expect:
        with(tool("financeGetMonthlySummary", [month: "2025-01"]).cash) {
            balance == 300
            !balanceEstimated
            withdrawnFromAtm == 1000
        }
        with(tool("financeGetMonthlySummary", [month: "2025-02"]).cash) {
            balance == 450
            balanceEstimated
            lastCountedInMonth == "2025-01"
            spentInCash == 50
        }
    }

    def "'#description' (#kind) is an ATM withdrawal: #expected"() {
        when:
        importAll(expense("2025-01-05", 10, description, [kind: kind, category: null]))

        then:
        tool("financeGetTransactions").transactions[0].atmWithdrawal == expected

        where:
        description                       | kind       || expected
        "WYPŁATA W BANKOMACIE"            | "EXPENSE"  || true
        "BANKOMAT EURONET"                | "TRANSFER" || true
        "PROWIZJA ZA WYPŁATĘ Z BANKOMATU" | "EXPENSE"  || false
        "WPŁATA W BANKOMACIE"             | "INCOME"   || false
        "WPŁATA W BANKOMACIE"             | "TRANSFER" || false
        "EURO-NET RTV AGD"                | "EXPENSE"  || false
    }

    def "trends align categories with months and fill gaps with zeros"() {
        given:
        importAll(expense("2025-01-31", 100, "LIDL"), expense("2025-03-01", 50, "LIDL"),
                expense("2025-03-02", 25, "ORLEN"), expense("2025-03-03", 500, "BANKOMAT"),
                expense("2025-02-03", 5000, "PENSJA", [kind: "INCOME", category: "SALARY"]))

        expect:
        with(tool("financeGetCategoryTrends", [from: "2025-01", to: "2025-03"])) {
            months == ["2025-01", "2025-02", "2025-03"]
            totals == [100.00, 0.00, 75.00]
            categories == [[category: "FOOD_AND_DRINKS", total: 150.00, values: [100.00, 0.00, 50.00]],
                           [category: "TRANSPORT", total: 25.00, values: [0.00, 0.00, 25.00]]]
        }
        tool("financeGetCategoryTrends", [from: "2025-01", to: "2025-03", kind: "INCOME"]).totals == [0.00, 5000.00, 0.00]
        tool("financeGetCategoryTrends", [from: "2025-01", to: "2025-03", kind: "TRANSFER"]).error.contains("EXPENSE or INCOME")
    }
}
