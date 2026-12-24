package com.healthassistant.finance

import spock.lang.Title

@Title("Finance: recurring payments")
class FinanceRecurringPaymentsSpec extends BaseFinanceSpec {

    def "a subscription is active although the month after the export has already begun"() {
        given:
        importAll(expense("2025-01-15", 43, "NETFLIX.COM 111"), expense("2025-02-15", 43, "NETFLIX.COM 222"),
                expense("2025-03-17", 49, "NETFLIX.COM 333"), expense("2025-03-31", 10, "KIOSK"))

        when:
        def result = tool("financeGetRecurringPayments")

        then:
        result.dataThrough == "2025-03-31"
        result.activeMonthlyTotal == 49
        result.payments == [[name: "NETFLIX.COM 333", category: "SUBSCRIPTIONS", amount: 49.00, amountVaries: true,
                             medianAmount: 43.00, typicalDayOfMonth: 15, paymentCount: 3, lastPaymentDate: "2025-03-17",
                             nextPaymentDate: "2025-04-15", status: "ACTIVE"]]
    }

    def "a payment missing in the last cycle is uncertain and its next date lies ahead of the data"() {
        given:
        importAll(expense("2025-01-05", 30, "PATRONITE"), expense("2025-02-05", 30, "PATRONITE"),
                expense("2025-03-05", 30, "PATRONITE"), expense("2025-04-30", 10, "KIOSK"))

        when:
        def result = tool("financeGetRecurringPayments")

        then:
        result.payments[0].status == "UNCERTAIN"
        result.payments[0].nextPaymentDate == "2025-05-05"
        result.activeMonthlyTotal == 0
    }

    def "everyday shopping, ATM withdrawals and rare payments are not recurring"() {
        given:
        def shopping = (0..<30).collect {
            expense(java.time.LocalDate.of(2025, 1, 1).plusDays(it * 3).toString(), 20 + it * 1.37, "LIDL")
        }
        importAll(*shopping, *["01", "02", "03"].collect { expense("2025-${it}-10", 500, "BANKOMAT") },
                expense("2025-01-01", 900, "UBEZPIECZENIE"), expense("2025-03-20", 900, "UBEZPIECZENIE"))

        expect:
        tool("financeGetRecurringPayments").payments == []
    }

    def "a subscription is found among other purchases from the same merchant"() {
        given:
        importAll(expense("2025-01-10", 49, "ALLEGRO"), expense("2025-02-10", 49, "ALLEGRO"),
                expense("2025-03-10", 49, "ALLEGRO"), expense("2025-01-12", 200, "ALLEGRO"),
                expense("2025-02-20", 15, "ALLEGRO"), expense("2025-03-11", 77, "ALLEGRO"))

        expect:
        tool("financeGetRecurringPayments").payments*.amount == [49.00]
    }

    def "a payment made at the turn of the month keeps its typical day"() {
        given:
        importAll(expense("2025-01-31", 2000, "CZYNSZ"), expense("2025-03-01", 2000, "CZYNSZ"),
                expense("2025-03-31", 2000, "CZYNSZ"), expense("2025-04-30", 2000, "CZYNSZ"))

        when:
        def payment = tool("financeGetRecurringPayments").payments[0]

        then:
        payment.typicalDayOfMonth == 31
        payment.nextPaymentDate == "2025-05-31"
    }

    def "without transactions the list is empty"() {
        expect:
        tool("financeGetRecurringPayments").payments == []
    }
}
