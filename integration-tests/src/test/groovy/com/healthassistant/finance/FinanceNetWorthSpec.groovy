package com.healthassistant.finance

import spock.lang.Title

@Title("Finance: monthly balances and net worth")
class FinanceNetWorthSpec extends BaseFinanceSpec {

    def snapshot(String month, Map... balances) {
        def result = tool("financeRecordMonthlySnapshot", [month: month, balances: balances as List])
        assert result.error == null
        return result
    }

    def "one call saves all balances and a repeated call corrects them"() {
        given:
        def ids = [business: account("mBank firmowe", "BUSINESS"), personal: account("mBank osobiste", "PERSONAL_SPENDING"),
                   savings: account("Oszczędnościowe", "PERSONAL_SAVINGS"), ike: account("IKE", "IKE"),
                   xtb: account("XTB", "BROKERAGE")]
        def balances = ids.values().collect { [accountId: it, balance: 1000.10, contributions: 100, note: "ok"] }

        when:
        def first = snapshot("2025-01", *balances)
        def second = snapshot("2025-01", [accountId: ids.ike, balance: 2000])

        then:
        first.saved == 5
        first.corrected == 0
        first.netWorth.netWorth == 5000.50
        second.saved == 0
        second.corrected == 1
        second.netWorth.netWorth == 6000.40
        jdbcTemplate.queryForObject("SELECT count(*) FROM finance_balance_snapshots", Integer) == 5
        jdbcTemplate.queryForMap("SELECT contributions, note FROM finance_balance_snapshots WHERE account_id = ?", ids.ike)
                .values().every { it == null }
    }

    def "an invalid entry saves nothing: #reason"() {
        given:
        account("IKE", "IKE")

        when:
        def result = tool("financeRecordMonthlySnapshot",
                [month: month, balances: [[accountId: 1, balance: 100]] + extra])

        then:
        result.error.contains(message)
        jdbcTemplate.queryForObject("SELECT count(*) FROM finance_balance_snapshots", Integer) == 0

        where:
        reason            | month     | extra                              || message
        "unknown account" | "2025-01" | [[accountId: 9, balance: 1]]       || "balances[1]: Account 9 does not exist"
        "bad balance"     | "2025-01" | [[accountId: 1, balance: "dużo"]]  || "balances[1]: Invalid balance"
        "duplicate"       | "2025-01" | [[accountId: 1, balance: 1]]       || "only once"
        "future month"    | "2999-01" | []                                 || "future"
        "bad month"       | "2025-13" | []                                 || "YYYY-MM"
    }

    def "net worth is compared month over month and since the end of last year"() {
        given:
        def personal = account("mBank", "PERSONAL_SPENDING")
        def xtb = account("XTB", "BROKERAGE")
        snapshot("2024-12", [accountId: personal, balance: 1000], [accountId: xtb, balance: 4000])
        snapshot("2025-01", [accountId: personal, balance: 1500], [accountId: xtb, balance: 4500, contributions: 300])
        snapshot("2025-02", [accountId: personal, balance: 1200], [accountId: xtb, balance: 5300, contributions: 1000])

        when:
        def result = tool("financeGetNetWorth")

        then:
        result.month == "2025-02"
        result.netWorth == 6500
        result.monthOverMonth == [sinceMonth: "2025-01", previousNetWorth: 6000.00, amount: 500.00, percent: 8.33]
        result.yearToDate == [sinceMonth: "2024-12", previousNetWorth: 5000.00, amount: 1500.00, percent: 30.00]
        with(result.accounts.find { it.name == "XTB" }) {
            balance == 5300
            change == 800
            changePercent == 17.78
            contributions == 1000
            investmentResult == -200
        }
        result.investments.balance == 5300
        result.investments.result == -200
        result.investments.accountsWithUnknownResult == []
    }

    def "a missing balance is carried forward and reported, a new account is pointed out"() {
        given:
        def personal = account("mBank", "PERSONAL_SPENDING")
        def ike = account("IKE", "IKE")
        def bonds = account("Obligacje", "OTHER")
        snapshot("2025-01", [accountId: personal, balance: 1000], [accountId: ike, balance: 2000])
        snapshot("2025-02", [accountId: personal, balance: 1100], [accountId: bonds, balance: 500])

        when:
        def result = tool("financeGetNetWorth")

        then:
        result.netWorth == 3600
        result.accounts.find { it.name == "IKE" }.carriedForward
        result.investments.accountsWithUnknownResult == ["IKE"]
        result.notes.size() == 2
        result.notes[0].contains("'IKE'") && result.notes[0].contains("2025-01")
        result.notes[1].contains("'Obligacje'")
    }

    def "a closed account stays in the history but stops counting after its last balance"() {
        given:
        def personal = account("mBank", "PERSONAL_SPENDING")
        def old = account("Stare konto", "OTHER")
        snapshot("2025-01", [accountId: personal, balance: 1000], [accountId: old, balance: 200])
        snapshot("2025-02", [accountId: personal, balance: 1200])
        tool("financeUpdateAccount", [accountId: old, active: false])

        expect:
        tool("financeGetNetWorthHistory", [from: "2025-01", to: "2025-12"]).months ==
                [[month: "2025-01", netWorth: 1200.00, change: null, accountsCarriedForward: []],
                 [month: "2025-02", netWorth: 1200.00, change: 0.00, accountsCarriedForward: []]]
    }

    def "net worth without any balance and invalid ranges are explained"() {
        expect:
        tool("financeGetNetWorth").error.contains("financeRecordMonthlySnapshot")
        tool("financeGetNetWorthHistory", [from: "2025-02", to: "2025-01"]).error.contains("after")
        tool("financeGetNetWorthHistory", [from: "2000-01", to: "2025-01"]).error.contains("at most 120")
    }
}
