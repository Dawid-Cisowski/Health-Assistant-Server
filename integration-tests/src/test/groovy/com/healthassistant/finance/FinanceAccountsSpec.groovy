package com.healthassistant.finance

import spock.lang.Title

@Title("Finance: MCP registration and the account registry")
class FinanceAccountsSpec extends BaseFinanceSpec {

    static final HEALTH_TOOL_COUNT = 44
    static final FINANCE_TOOL_COUNT = 21

    def "tools/list shows every health tool next to the finance tools"() {
        when:
        def names = listTools()*.name

        then:
        names.containsAll(["getStepsData", "recordMeal", "getDailySummary", "saveUserMemory", "getMedicalExams"])
        names.count { !it.startsWith("finance") } == HEALTH_TOOL_COUNT
        names.count { it.startsWith("finance") } == FINANCE_TOOL_COUNT
        names.containsAll(["financeRegisterAccount", "financeListAccounts", "financeUpdateAccount",
                           "financeImportTransactions", "financeRecordExpense", "financeGetTransactions",
                           "financeFindDuplicateTransactions", "financeDeleteTransactions",
                           "financeRecordPositions", "financeGetPositions", "financeGetPortfolioAllocation"])
    }

    def "all of the user's account types can be registered and listed"() {
        given:
        def accounts = ["mBank firmowe": "BUSINESS", "mBank osobiste": "PERSONAL_SPENDING",
                        "Konto oszczędnościowe": "PERSONAL_SAVINGS", "IKE": "IKE", "XTB": "BROKERAGE",
                        "Portfel": "CASH", "Obligacje": "OTHER"]

        when:
        accounts.each { name, type -> account(name, type) }
        def listed = tool("financeListAccounts").accounts

        then:
        listed.collectEntries { [it.name, it.type] } == accounts
        listed.every { it.currency == "PLN" && it.active }
    }

    def "an account can be updated partially and deactivated"() {
        given:
        def id = account("XTB", "BROKERAGE")

        when:
        def updated = tool("financeUpdateAccount", [accountId: id, institution: "XTB S.A.", active: false])

        then:
        updated.name == "XTB"
        updated.institution == "XTB S.A."
        !updated.active
        tool("financeListAccounts").accounts.isEmpty()
        tool("financeListAccounts", [includeInactive: true]).accounts*.id == [id]
    }

    def "invalid account input is explained: #reason"() {
        given:
        account("IKE", "IKE")

        expect:
        tool("financeRegisterAccount", arguments).error.contains(message)

        where:
        reason           | arguments                                       || message
        "blank name"     | [name: " ", type: "IKE"]                        || "name is required"
        "unknown type"   | [name: "X", type: "CRYPTO"]                     || "allowed values: BUSINESS"
        "duplicate name" | [name: "ike", type: "IKE"]                      || "already exists"
        "other currency" | [name: "USD", type: "OTHER", currency: "USD"]   || "Only PLN"
    }

    def "account numbers are never stored"() {
        when:
        def created = tool("financeRegisterAccount",
                [name: "mBank 61 1090 1014 0000 0712 1981 2874", type: "BUSINESS", institution: "PL61109010140000071219812874"])

        then:
        created.name == "mBank [numer usunięty]"
        created.institution == "[numer usunięty]"
    }
}
