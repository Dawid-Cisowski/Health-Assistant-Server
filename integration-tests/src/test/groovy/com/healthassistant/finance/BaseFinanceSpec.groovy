package com.healthassistant.finance

import com.healthassistant.BaseIntegrationSpec
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import io.restassured.RestAssured
import io.restassured.response.Response

/** Calls the finance tools the way the agent does: over /mcp with a Bearer token. */
abstract class BaseFinanceSpec extends BaseIntegrationSpec {

    private String sessionId

    def setup() {
        jdbcTemplate.execute("TRUNCATE finance_positions, finance_transactions, finance_balance_snapshots, finance_accounts RESTART IDENTITY")
        sessionId = null
    }

    Response mcpPost(String token, String session, Object body, String path = "/mcp") {
        def request = RestAssured.given()
                .header("Authorization", "Bearer ${token}")
                .header("Accept", "application/json, text/event-stream")
                .contentType("application/json; charset=UTF-8")
                .body(JsonOutput.toJson(body).getBytes("UTF-8"))
        if (session != null) {
            request.header("Mcp-Session-Id", session)
        }
        return request.post(path).then().extract().response()
    }

    String openSession(String token) {
        def response = mcpPost(token, null, [jsonrpc: "2.0", id: 0, method: "initialize", params: [
                protocolVersion: "2025-03-26", capabilities: [:], clientInfo: [name: "finance-spec", version: "1"]]])
        assert response.statusCode() == 200
        def session = response.header("Mcp-Session-Id")
        assert mcpPost(token, session, [jsonrpc: "2.0", method: "notifications/initialized"]).statusCode() in [200, 202]
        return session
    }

    /** The response is either plain JSON or a server-sent event carrying it. */
    static Map jsonRpc(Response response) {
        assert response.statusCode() == 200
        def body = new String(response.asByteArray(), "UTF-8")
        def json = body.startsWith("{") ? body
                : body.readLines().findAll { it.startsWith("data:") }.last().substring("data:".length())
        return new JsonSlurper().parseText(json) as Map
    }

    List<Map> listTools() {
        sessionId = sessionId ?: openSession(TEST_API_KEY)
        return jsonRpc(mcpPost(TEST_API_KEY, sessionId, [jsonrpc: "2.0", id: 1, method: "tools/list"])).result.tools
    }

    def tool(String name, Map arguments = [:]) {
        sessionId = sessionId ?: openSession(TEST_API_KEY)
        def message = jsonRpc(mcpPost(TEST_API_KEY, sessionId,
                [jsonrpc: "2.0", id: 2, method: "tools/call", params: [name: name, arguments: arguments]]))
        assert message.error == null
        return new JsonSlurper().parseText(message.result.content[0].text as String)
    }

    long account(String name, String type) {
        return tool("financeRegisterAccount", [name: name, type: type]).id as long
    }

    static Map expense(String date, Number amount, String description, Map overrides = [:]) {
        return [date: date, amount: amount, kind: "EXPENSE", category: "OTHER", description: description,
                idempotencyKey: "mbank-${date}-${amount}-${description.toLowerCase()}-1".toString(),
                source: "MBANK_PDF"] + overrides
    }

    void importAll(Map... transactions) {
        def result = tool("financeImportTransactions", [transactions: transactions as List])
        assert result.imported == transactions.length : result.errors
    }
}
