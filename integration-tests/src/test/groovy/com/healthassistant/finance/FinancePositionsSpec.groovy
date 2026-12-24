package com.healthassistant.finance

import spock.lang.Title

@Title("Finance: investment positions and portfolio allocation")
class FinancePositionsSpec extends BaseFinanceSpec {

    static Map position(String ticker, Number value, Map overrides = [:]) {
        return [ticker: ticker, instrumentName: "Instrument ${ticker}".toString(), category: "ETF", volume: 1.5,
                valuePln: value, netProfitPln: 10] + overrides
    }

    def record(long accountId, String month, Map... positions) {
        def result = tool("financeRecordPositions", [accountId: accountId, month: month, positions: positions as List])
        assert result.error == null
        return result
    }

    int storedPositions() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM finance_positions", Integer)
    }

    def "positions are saved in one call and read back by value with their shares"() {
        given:
        def xtb = account("XTB", "BROKERAGE")

        when:
        def saved = record(xtb, "2025-01",
                position("ETFBW20TR.PL", 250, [netProfitPln: -20.50]),
                position("nvda.us", 750, [instrumentName: "Nvidia", category: "STOCK", volume: 0.12345678,
                                          currentPrice: 134.29, openPrice: 101.3333333333, netProfitPln: 120.25]))
        def read = tool("financeGetPositions", [accountId: xtb])

        then:
        saved == [accountId: xtb, month: "2025-01", saved: 2, totalValuePln: 1000.00]
        read.accounts.size() == 1
        with(read.accounts[0]) {
            accountId == xtb
            name == "XTB"
            month == "2025-01"
            totalValuePln == 1000
            totalNetProfitPln == 99.75
            accountBalance == null
            cashPln == null
            positions*.ticker == ["NVDA.US", "ETFBW20TR.PL"]
            positions*.sharePercent == [75.00, 25.00]
            positions[0].instrumentName == "Nvidia"
            positions[0].category == "STOCK"
            positions[0].volume == 0.12345678
            positions[0].currentPrice == 134.29
            positions[0].openPrice == 101.33333333
            positions[0].netProfitPln == 120.25
            positions[1].currentPrice == null
            positions[1].netProfitPln == -20.50
        }
    }

    def "purchase lots of one ticker are kept apart and summed up per ticker"() {
        given:
        def xtb = account("XTB", "BROKERAGE")
        def export = [
                position("NVDA.US", 300, [positionId: "101", openTime: "2024-07-10 15:30:25", volume: 1, openPrice: 100, netProfitPln: 80]),
                position("NVDA.US", 600, [positionId: "102", openTime: "2024-12-02T14:00:00Z", volume: 3, openPrice: 140, netProfitPln: -30.50]),
                position("CSPX.UK", 100, [positionId: "103", openTime: "2024-12-03", volume: 2])] as Map[]

        when:
        def saved = record(xtb, "2025-01", export)
        record(xtb, "2025-01", export)
        def read = tool("financeGetPositions", [accountId: xtb]).accounts[0]

        then:
        saved.saved == 3
        storedPositions() == 3
        read.positions.collect { [it.ticker, it.positionId, it.openTime, it.openPrice, it.valuePln, it.netProfitPln] } == [
                ["NVDA.US", "102", "2024-12-02T15:00:00+01:00", 140.0, 600.00, -30.50],
                ["NVDA.US", "101", "2024-07-10T15:30:25+02:00", 100.0, 300.00, 80.00],
                ["CSPX.UK", "103", "2024-12-03T00:00:00+01:00", null, 100.00, 10.00]]

        and: "the average is weighted by volume: (1 * 100 + 3 * 140) / 4"
        with(read.byTicker[0]) {
            ticker == "NVDA.US"
            lotCount == 2
            volume == 4
            valuePln == 900
            sharePercent == 90
            netProfitPln == 49.50
            averageOpenPrice == 130
        }
        read.byTicker[1].averageOpenPrice == null
        read.totalValuePln == 1000
    }

    def "lots without a positionId may repeat, also next to lots that have one"() {
        given:
        def ike = account("IKE", "IKE")

        when:
        record(ike, "2025-01", position("ETFBW20TR.PL", 100, [openPrice: 50]), position("ETFBW20TR.PL", 100, [openPrice: 50]),
                position("ETFBW20TR.PL", 200, [openPrice: 60, positionId: "7"]), position("ETFBW20TR.PL", 50, [positionId: " "]))
        def read = tool("financeGetPositions", [accountId: ike]).accounts[0]

        then:
        read.positions*.positionId == ["7", null, null, null]
        read.byTicker*.lotCount == [4]
        read.byTicker[0].valuePln == 450
        read.byTicker[0].averageOpenPrice == null
    }

    def "the same positionId may appear in different months and accounts"() {
        given:
        def xtb = account("XTB", "BROKERAGE")
        def ike = account("IKE", "IKE")

        when:
        record(xtb, "2025-01", position("CSPX.UK", 1, [positionId: "1"]))
        record(xtb, "2025-02", position("CSPX.UK", 1, [positionId: "1"]))
        record(ike, "2025-02", position("CSPX.UK", 1, [positionId: "1"]))

        then:
        storedPositions() == 3
    }

    def "a repeated import replaces the whole month and leaves other months and accounts alone"() {
        given:
        def xtb = account("XTB", "BROKERAGE")
        def ike = account("IKE", "IKE")
        record(xtb, "2025-01", position("CSPX.UK", 100))
        record(ike, "2025-02", position("CSPX.UK", 300))
        def export = [position("CSPX.UK", 500), position("NVDA.US", 200)] as Map[]

        when:
        record(xtb, "2025-02", export)
        record(xtb, "2025-02", export)

        then:
        storedPositions() == 4

        when: "a position was sold"
        record(xtb, "2025-02", position("CSPX.UK", 550))

        then:
        tool("financeGetPositions", [accountId: xtb]).accounts[0].positions*.valuePln == [550.00]
        tool("financeGetPositions", [accountId: xtb, month: "2025-01"]).accounts[0].positions*.valuePln == [100.00]
        tool("financeGetPositions", [accountId: ike]).accounts[0].positions*.valuePln == [300.00]
    }

    def "an invalid entry saves nothing and keeps the previous set: #reason"() {
        given:
        account("XTB", "BROKERAGE")
        account("mBank", "PERSONAL_SPENDING")
        record(1, "2025-01", position("OLD.US", 1))

        when:
        def result = tool("financeRecordPositions", [accountId: 1, month: "2025-01",
                                                     positions: [position("CSPX.UK", 100, [positionId: "101"]),
                                                                 position("NVDA.US", 5) + broken]] + call)

        then:
        result.error.contains(message)
        jdbcTemplate.queryForList("SELECT ticker FROM finance_positions", String) == ["OLD.US"]

        where:
        reason                   | broken                      | call                 || message
        "not an investment"      | [:]                         | [accountId: 2]       || "IKE or BROKERAGE"
        "unknown account"        | [:]                         | [accountId: 9]       || "Account 9 does not exist"
        "bad month"              | [:]                         | [month: "2025-13"]   || "YYYY-MM"
        "future month"           | [:]                         | [month: "2999-01"]   || "future"
        "empty list"             | [:]                         | [positions: []]      || "cannot be empty"
        "negative value"         | [valuePln: -1]              | [:]                  || "positions[1]: valuePln cannot be negative"
        "zero volume"            | [volume: 0]                 | [:]                  || "positions[1]: volume must be positive"
        "volume rounding to 0"   | [volume: "1e-999999999"]    | [:]                  || "positions[1]: volume"
        "negative price"         | [openPrice: -3]             | [:]                  || "positions[1]: openPrice must be positive"
        "text volume"            | [volume: "dużo"]            | [:]                  || "expected a number"
        "blank ticker"           | [ticker: " "]               | [:]                  || "positions[1]: ticker is required"
        "no instrument name"     | [instrumentName: null]      | [:]                  || "instrumentName is required"
        "no profit"              | [netProfitPln: null]        | [:]                  || "netProfitPln is required"
        "unknown category"       | [category: "CRYPTO"]        | [:]                  || "allowed values: STOCK, ETF, ETC, CFD, OTHER"
        "positionId repeated"    | [positionId: "101"]         | [:]                  || "only once in positions, repeated: 101"
        "positionId too long"    | [positionId: "1" * 51]      | [:]                  || "positions[1]: positionId must be at most 50"
        "account number as id"   | [positionId: "61109010140000071219812874"] | [:]   || "bank account number"
        "bad open time"          | [openTime: "2025-02-30 10:00:00"] | [:]            || "positions[1]: Invalid openTime"
        "future open time"       | [openTime: "2999-01-01"]    | [:]                  || "openTime cannot be in the future"
    }

    def "cash is the recorded balance of the same month minus the positions, net worth ignores positions"() {
        given:
        def xtb = account("XTB", "BROKERAGE")
        tool("financeRecordMonthlySnapshot", [month: "2025-01", balances: [[accountId: xtb, balance: 1200]]])
        record(xtb, "2025-01", position("CSPX.UK", 1000))
        record(xtb, "2025-02", position("CSPX.UK", 1100))

        expect:
        with(tool("financeGetPositions", [accountId: xtb, month: "2025-01"]).accounts[0]) {
            accountBalance == 1200
            cashPln == 200
        }
        tool("financeGetPositions", [accountId: xtb]).accounts[0].cashPln == null
        tool("financeGetNetWorth").netWorth == 1200
        tool("financeGetNetWorth").month == "2025-01"
    }

    def "without an account every account is returned with its own latest month"() {
        given:
        def xtb = account("XTB", "BROKERAGE")
        def ike = account("IKE", "IKE")
        record(xtb, "2025-01", position("CSPX.UK", 100))
        record(xtb, "2025-02", position("CSPX.UK", 200))
        record(ike, "2025-01", position("CSPX.UK", 300))

        expect:
        tool("financeGetPositions").accounts.collect { [it.name, it.month] } == [["XTB", "2025-02"], ["IKE", "2025-01"]]
        tool("financeGetPositions", [month: "2025-02"]).accounts*.name == ["XTB"]
        tool("financeGetPositions", [month: "2024-12"]).accounts == []
        tool("financeGetPositions", [accountId: 77]).error.contains("does not exist")
        tool("financeGetPositions", [month: "styczeń"]).error.contains("YYYY-MM")
    }

    def "allocation adds up tickers and categories across XTB and IKE"() {
        given:
        def xtb = account("XTB", "BROKERAGE")
        def ike = account("IKE", "IKE")
        record(xtb, "2025-01", position("OLD.US", 999))
        record(xtb, "2025-02", position("CSPX.UK", 300, [volume: 1]), position("NVDA.US", 200, [category: "STOCK", netProfitPln: -40]))
        record(ike, "2025-02", position("CSPX.UK", 150, [volume: 1, positionId: "1"]),
                position("CSPX.UK", 250, [volume: 1.5, positionId: "2", netProfitPln: 0]), position("SGLN.UK", 100, [category: "ETC"]))

        when:
        def allocation = tool("financeGetPortfolioAllocation")

        then:
        allocation.month == "2025-02"
        allocation.totalValuePln == 1000
        allocation.totalNetProfitPln == -10
        allocation.byTicker.collect { [it.ticker, it.volume, it.valuePln, it.sharePercent, it.netProfitPln] } ==
                [["CSPX.UK", 3.5, 700.00, 70.00, 20.00], ["NVDA.US", 1.5, 200.00, 20.00, -40.00],
                 ["SGLN.UK", 1.5, 100.00, 10.00, 10.00]]
        allocation.byCategory.collect { [it.category, it.valuePln, it.sharePercent] } ==
                [["ETF", 700.00, 70.00], ["STOCK", 200.00, 20.00], ["ETC", 100.00, 10.00]]
        allocation.byAccount.collect { [it.name, it.valuePln, it.sharePercent] } ==
                [["IKE", 500.00, 50.00], ["XTB", 500.00, 50.00]]
        allocation.accountsWithoutPositions == []
    }

    def "allocation points out an account that was not imported for the month"() {
        given:
        def xtb = account("XTB", "BROKERAGE")
        account("IKE", "IKE")
        account("mBank", "PERSONAL_SPENDING")
        record(xtb, "2025-02", position("CSPX.UK", 0))

        when:
        def allocation = tool("financeGetPortfolioAllocation", [month: "2025-02"])

        then: "worthless positions do not break the shares"
        allocation.byTicker[0].sharePercent == null
        allocation.accountsWithoutPositions == ["IKE"]
        tool("financeGetPortfolioAllocation", [month: "2025-01"]).totalValuePln == 0
    }

    def "allocation without any positions is explained"() {
        expect:
        tool("financeGetPortfolioAllocation").error.contains("financeRecordPositions")
    }

    def "account numbers are removed from instrument names"() {
        given:
        def xtb = account("XTB", "BROKERAGE")

        when:
        record(xtb, "2025-01", position("CSPX.UK", 1, [instrumentName: "Core S&P 500 61109010140000071219812874"]))

        then:
        tool("financeGetPositions").accounts[0].positions[0].instrumentName == "Core S&P 500 [numer usunięty]"
    }
}
