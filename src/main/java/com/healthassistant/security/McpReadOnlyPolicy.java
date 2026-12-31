package com.healthassistant.security;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Set;
import java.util.stream.Stream;

/**
 * Decides which MCP messages a read-only API key may send. Every MCP call is an HTTP POST, so the HTTP method
 * says nothing about it; tools are allowed by name prefix and anything unknown is denied.
 */
final class McpReadOnlyPolicy {

    private static final Set<String> READ_TOOL_PREFIXES =
            Set.of("get", "search", "export", "financeGet", "financeList", "financeFind");

    private McpReadOnlyPolicy() {
    }

    static boolean allows(String body, ObjectMapper objectMapper) {
        try {
            var message = objectMapper.readTree(body);
            var messages = message.isArray() ? message.valueStream() : Stream.of(message);
            return messages.allMatch(McpReadOnlyPolicy::isReadOnly);
        } catch (JacksonException e) {
            return false;
        }
    }

    private static boolean isReadOnly(JsonNode message) {
        if (!message.isObject()) {
            return false;
        }
        if (!"tools/call".equals(message.path("method").asString(""))) {
            return true;
        }
        var toolName = message.path("params").path("name").asString("");
        return READ_TOOL_PREFIXES.stream().anyMatch(toolName::startsWith);
    }
}
