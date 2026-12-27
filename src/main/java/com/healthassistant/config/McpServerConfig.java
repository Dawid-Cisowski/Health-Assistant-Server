package com.healthassistant.config;

import io.modelcontextprotocol.server.McpServer;
import org.springframework.ai.mcp.customizer.McpServerCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Preserves the MCP tool input validation contract after upgrading to Spring AI 2.1 / MCP Java SDK 2.2.
 * <p>
 * MCP Java SDK 2.2 enables strict JSON Schema input validation by default, which short-circuits
 * {@code tools/call} with a plain-text error before invoking the tool method. Existing MCP tools
 * (such as {@code financeImportTransactions} and {@code financeRecordPositions}) perform their own
 * domain validation and return structured JSON errors (including per-item partial-batch errors).
 */
@Configuration
@ConditionalOnProperty(name = "spring.ai.mcp.server.enabled", havingValue = "true")
class McpServerConfig {

    @Bean
    McpServerCustomizer<McpServer.SyncSpecification<?>> mcpSyncServerCustomizer() {
        return spec -> spec.validateToolInputs(false);
    }
}
