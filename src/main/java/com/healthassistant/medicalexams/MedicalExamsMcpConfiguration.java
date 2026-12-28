package com.healthassistant.medicalexams;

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

import java.util.Arrays;

@Configuration
@ImportRuntimeHints(MedicalExamsMcpConfiguration.ToolHints.class)
class MedicalExamsMcpConfiguration {

    @Bean
    @ConditionalOnProperty(name = "spring.ai.mcp.server.enabled", havingValue = "true")
    ToolCallbackProvider medicalExamsMcpTools(MedicalExamMcpTools medicalExamMcpTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(medicalExamMcpTools)
                .build();
    }

    static class ToolHints implements RuntimeHintsRegistrar {

        @Override
        public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
            Arrays.stream(MedicalExamMcpTools.class.getDeclaredMethods())
                    .filter(method -> method.isAnnotationPresent(Tool.class))
                    .forEach(method -> hints.reflection().registerMethod(method, ExecutableMode.INVOKE));
            new BindingReflectionHintsRegistrar().registerReflectionHints(hints.reflection(),
                    MedicalExamMcpTools.ToolError.class,
                    MedicalExamMcpTools.ResultItem.class,
                    MedicalExamMcpService.RecordMedicalExamResponse.class,
                    MedicalExamMcpService.MedicalDataExportResponse.class,
                    MedicalExamMcpService.RequestAttachmentUploadResponse.class,
                    MedicalExamMcpService.ConfirmAttachmentUploadResponse.class,
                    MedicalExamMcpService.DeleteMedicalExamResponse.class);
        }
    }
}
