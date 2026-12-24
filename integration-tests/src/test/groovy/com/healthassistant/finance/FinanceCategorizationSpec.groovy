package com.healthassistant.finance

import spock.lang.Title

@Title("Finance: categorization rules")
class FinanceCategorizationSpec extends BaseFinanceSpec {

    static final SEEDED_RULES = 18

    def cleanup() {
        jdbcTemplate.update("DELETE FROM finance_categorization_rules WHERE id > ?", SEEDED_RULES)
    }

    def "seeded rules are listed in the order they apply"() {
        when:
        def rules = tool("financeListCategorizationRules").rules

        then:
        rules.size() == SEEDED_RULES
        rules[0].pattern == "GOOGLE CLOUD"
        rules.find { it.pattern == "ŻABKA" }.category == "FOOD_AND_DRINKS"
    }

    def "a new rule recategorizes only uncategorized transactions and reports how many"() {
        given:
        importAll(expense("2025-01-01", 10, "PIEKARNIA U JANA"), expense("2025-01-02", 20, "Piekarnia Złoty Kłos"),
                expense("2025-01-03", 30, "PIEKARNIA FIRMOWA", [category: "BUSINESS"]),
                expense("2025-01-04", 40, "KIOSK"),
                expense("2025-01-05", 50, "ODSETKI", [kind: "INCOME", category: "OTHER_INCOME"]))
        tool("financeAddCategorizationRule", [pattern: "piekarnia", category: "FOOD_AND_DRINKS"])
        tool("financeAddCategorizationRule", [pattern: "ODSETKI", category: "INTEREST"])

        when:
        def report = tool("financeRecategorize")

        then:
        report == [examined: 4, changed: 3, stillUncategorized: 1, changedByCategory: [FOOD_AND_DRINKS: 2, INTEREST: 1]]
        tool("financeGetTransactions").transactions*.category ==
                ["INTEREST", "OTHER", "BUSINESS", "FOOD_AND_DRINKS", "FOOD_AND_DRINKS"]
        tool("financeRecategorize").changed == 0
    }

    def "the lower priority number wins"() {
        given:
        tool("financeAddCategorizationRule", [pattern: "LIDL PALIWO", category: "TRANSPORT", priority: 10])

        when:
        importAll(expense("2025-01-01", 10, "LIDL PALIWO 24"))

        then:
        tool("financeGetTransactions").transactions[0].category == "TRANSPORT"
    }

    def "a deleted rule no longer applies"() {
        given:
        def id = tool("financeAddCategorizationRule", [pattern: "KINO", category: "ENTERTAINMENT"]).id

        when:
        def result = tool("financeDeleteCategorizationRule", [ruleId: id])
        importAll(expense("2025-01-01", 10, "KINO"))

        then:
        result.deleted.pattern == "KINO"
        tool("financeGetTransactions").transactions[0].category == "OTHER"
        tool("financeDeleteCategorizationRule", [ruleId: id]).error.contains("does not exist")
    }

    def "an invalid rule is explained: #reason"() {
        expect:
        tool("financeAddCategorizationRule", arguments).error.contains(message)

        where:
        reason           | arguments                                                || message
        "too short"      | [pattern: "%", category: "HEALTH"]                       || "at least 2"
        "duplicate"      | [pattern: "zabka", category: "HEALTH"]                   || "already has this pattern"
        "category"       | [pattern: "ABC", category: "FOO"]                        || "allowed values"
        "OTHER"          | [pattern: "ABC", category: "OTHER"]                      || "not categorized"
        "priority"       | [pattern: "ABC", category: "HEALTH", priority: 0]        || "between 1 and"
    }
}
