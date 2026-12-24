package com.healthassistant.finance;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

@Configuration
class FinanceConfiguration {

    private static final ZoneId WARSAW = ZoneId.of("Europe/Warsaw");

    @Bean
    Clock financeClock() {
        return Clock.system(WARSAW);
    }

    @Bean
    @ConditionalOnProperty(name = "spring.ai.mcp.server.enabled", havingValue = "true")
    ToolCallbackProvider financeMcpTools(FinanceTools financeTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(financeTools)
                .build();
    }
}
