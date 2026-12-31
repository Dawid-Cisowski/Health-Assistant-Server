package com.healthassistant.finance;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.ExecutableMode;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;

import java.time.Clock;
import java.time.ZoneId;
import java.util.Arrays;

@Configuration
@ImportRuntimeHints(FinanceConfiguration.ToolHints.class)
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

    /** Same as for the health tools: Spring AI finds tool methods and serializes their records by reflection. */
    static class ToolHints implements RuntimeHintsRegistrar {

        @Override
        public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
            Arrays.stream(FinanceTools.class.getDeclaredMethods())
                    .filter(method -> method.isAnnotationPresent(Tool.class))
                    .forEach(method -> hints.reflection().registerMethod(method, ExecutableMode.INVOKE));
            new BindingReflectionHintsRegistrar().registerReflectionHints(hints.reflection(),
                    FinanceTools.ToolError.class,
                    FinanceTools.AccountList.class,
                    FinanceTools.RuleList.class,
                    FinanceTools.ImportItem.class,
                    FinanceTools.BalanceItem.class,
                    FinanceTools.PositionItem.class,
                    PositionService.RecordedPositions.class,
                    PositionService.Positions.class,
                    PositionService.PortfolioAllocation.class,
                    FinanceTransactionService.ImportResult.class,
                    FinanceTransactionService.DeleteResult.class,
                    FinanceTransactionService.DuplicateReport.class,
                    FinanceTransactionService.RecordResult.class,
                    FinanceTransactionService.TransactionList.class,
                    NetWorthService.SnapshotResult.class,
                    NetWorthService.NetWorthHistory.class,
                    MonthlySummaryService.MonthlySummary.class,
                    CategoryTrendService.CategoryTrends.class,
                    CategorizationService.DeletedRule.class,
                    CategorizationService.RecategorizationReport.class,
                    RecurringPaymentService.RecurringPayments.class);
        }
    }
}
