package com.healthassistant.medicalexamimport;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;

@Service
@ConditionalOnProperty(name = "app.medicalexams.ai-interpretation.enabled", havingValue = "false", matchIfMissing = true)
class NoOpMedicalExamSectionInterpreter implements MedicalExamSectionInterpreter {

    @Override
    public List<String> interpretSections(List<ExtractedExamData.ExtractedSectionData> sections) {
        return Collections.nCopies(sections.size(), null);
    }
}
