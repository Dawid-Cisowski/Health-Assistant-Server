package com.healthassistant.finance

import groovy.json.JsonOutput
import spock.lang.Title

@Title("Finance: who can reach the MCP endpoint")
class FinanceAccessSpec extends BaseFinanceSpec {

    static final INITIALIZE = [jsonrpc: "2.0", id: 0, method: "initialize", params: [
            protocolVersion: "2025-03-26", capabilities: [:], clientInfo: [name: "spec", version: "1"]]]

    /** Raw connection: RestAssured would normalize the path before sending it. */
    private int statusWithoutCredentials(String path) {
        def connection = new URL("http://localhost:${port}${path}").openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("Accept", "application/json, text/event-stream")
        connection.outputStream.withWriter { it << JsonOutput.toJson(INITIALIZE) }
        return connection.responseCode
    }

    def "no spelling of the MCP path opens a session without credentials: #path"() {
        expect: "4xx from the filters or 500 from the catch-all handler for unmapped paths, but never a session"
        statusWithoutCredentials(path) == status

        where:
        path        || status
        "/mcp"      || 401
        "/sse"      || 401
        "/%6dcp"    || 401
        "/mcp;a=b"  || 401
        "/%73se"    || 401
        "/sse;a=b"  || 401
        "/x/../mcp" || 401
        "//mcp"     || 401
        "/mcp/"     || 500
    }

    def "a wrong key is rejected"() {
        expect:
        mcpPost("wrong-key-wrong-key-wrong-key-wrong-key", null, INITIALIZE).statusCode() == 401
    }

    def "the read-only key lists and reads"() {
        given:
        account("IKE", "IKE")
        def session = openSession(TEST_READ_ONLY_API_KEY)

        expect:
        jsonRpc(mcpPost(TEST_READ_ONLY_API_KEY, session, [jsonrpc: "2.0", id: 1, method: "tools/list"])).result.tools
        [["financeListAccounts", [:]], ["financeGetTransactions", [:]], ["financeGetPositions", [:]],
         ["financeGetPortfolioAllocation", [:]], ["financeFindDuplicateTransactions", [month: "2026-12"]],
         ["getUserMemories", [:]]].every { name, arguments ->
            def response = mcpPost(TEST_READ_ONLY_API_KEY, session, toolCall(name, arguments))
            jsonRpc(response).result != null
        }
    }

    def "the read-only key cannot modify anything: #name"() {
        given:
        def session = openSession(TEST_READ_ONLY_API_KEY)

        when:
        def response = mcpPost(TEST_READ_ONLY_API_KEY, session, toolCall(name, [name: "X", type: "IKE"]), path)

        then:
        response.statusCode() == 403
        response.jsonPath().getString("code") == "API_KEY_READ_ONLY"
        jdbcTemplate.queryForObject("SELECT count(*) FROM finance_accounts", Integer) == 0

        where:
        name                        | path
        "financeRegisterAccount"    | "/mcp"
        "financeRegisterAccount"    | "/sse"
        "financeImportTransactions" | "/mcp"
        "financeDeleteTransactions" | "/mcp"
        "financeRecordPositions"    | "/mcp"
        "recordMeal"                | "/mcp"
        "saveUserMemory"            | "/mcp"
    }

    def "a write hidden in a JSON-RPC batch is rejected too"() {
        given:
        def session = openSession(TEST_READ_ONLY_API_KEY)
        def batch = [toolCall("financeListAccounts", [:]), toolCall("financeRegisterAccount", [name: "X", type: "IKE"])]

        expect:
        mcpPost(TEST_READ_ONLY_API_KEY, session, batch).statusCode() == 403
    }

    def "the read-only key cannot write over the REST API"() {
        expect:
        mcpPost(TEST_READ_ONLY_API_KEY, null, [events: []], "/v1/health-events").statusCode() == 403
    }

    static Map toolCall(String name, Map arguments) {
        return [jsonrpc: "2.0", id: 5, method: "tools/call", params: [name: name, arguments: arguments]]
    }
}
