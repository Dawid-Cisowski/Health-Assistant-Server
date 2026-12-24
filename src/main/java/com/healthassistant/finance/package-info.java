/**
 * Personal finance: accounts, transactions, monthly balances and categorization, exposed only as MCP tools.
 * Closed module: it depends on no health module and no health module depends on it.
 */
@org.springframework.modulith.ApplicationModule(
        displayName = "Finance",
        allowedDependencies = {}
)
package com.healthassistant.finance;
