package com.healthassistant.assistant;

import com.healthassistant.bodymeasurements.api.BodyMeasurementsFacade;
import com.healthassistant.bodymeasurements.api.dto.BodyPart;
import com.healthassistant.bodymeasurements.api.dto.UpdateBodyMeasurementRequest;
import com.healthassistant.dailysummary.api.DailySummaryFacade;
import com.healthassistant.healthevents.api.HealthEventsFacade;
import com.healthassistant.mealcatalog.api.MealCatalogFacade;
import com.healthassistant.healthevents.api.dto.StoreHealthEventsCommand;
import com.healthassistant.healthevents.api.dto.StoreHealthEventsResult;
import com.healthassistant.healthevents.api.dto.payload.BodyMeasurementPayload;
import com.healthassistant.healthevents.api.dto.payload.HealthRating;
import com.healthassistant.healthevents.api.dto.payload.MealType;
import com.healthassistant.healthevents.api.dto.payload.SleepSessionPayload;
import com.healthassistant.healthevents.api.dto.payload.WeightMeasurementPayload;
import com.healthassistant.healthevents.api.dto.payload.WorkoutPayload;
import com.healthassistant.healthevents.api.model.DeviceId;
import com.healthassistant.healthevents.api.model.IdempotencyKey;
import com.healthassistant.meals.api.MealsFacade;
import com.healthassistant.meals.api.dto.RecordMealRequest;
import com.healthassistant.meals.api.dto.UpdateMealRequest;
import com.healthassistant.medicalexams.api.MedicalExamsFacade;
import com.healthassistant.sleep.api.SleepFacade;
import com.healthassistant.steps.api.StepsFacade;
import com.healthassistant.weight.api.WeightFacade;
import com.healthassistant.workout.api.WorkoutFacade;
import com.healthassistant.config.AiMetricsRecorder;
import com.healthassistant.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;


@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = "app.assistant.enabled", havingValue = "true", matchIfMissing = true)
public class HealthTools {

    static final String TOOL_CONTEXT_DEVICE_ID = "deviceId";

    private static final int MAX_DATE_RANGE_DAYS = 365;
    private static final int MAX_HISTORICAL_YEARS = 5;

    private final StepsFacade stepsFacade;
    private final SleepFacade sleepFacade;
    private final WorkoutFacade workoutFacade;
    private final DailySummaryFacade dailySummaryFacade;
    private final MealsFacade mealsFacade;
    private final WeightFacade weightFacade;
    private final BodyMeasurementsFacade bodyMeasurementsFacade;
    private final HealthEventsFacade healthEventsFacade;
    private final MealCatalogFacade mealCatalogFacade;
    private final MedicalExamsFacade medicalExamsFacade;
    private final ObjectMapper objectMapper;
    private final AiMetricsRecorder aiMetrics;
    private final AppProperties appProperties;
    private final UserMemoryService userMemoryService;

    // ==================== READ TOOLS ====================

    @Tool(name = "getStepsData",
          description = "Retrieves user's step data for the given date range. Returns step count, distance, active hours and minutes. " +
                        "PARAMETERS: startDate and endDate must be in ISO-8601 format (YYYY-MM-DD), e.g. '2025-11-24'.")
    public Object getStepsData(String startDate, String endDate, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Fetching steps data for device {} from {} to {}", maskDeviceId(deviceId), startDate, endDate);

        return validateAndExecuteRangeQuery("getStepsData", startDate, endDate, (start, end) -> {
            var result = stepsFacade.getRangeSummary(deviceId, start, end);
            log.info("Steps data fetched: {} total steps over {} days", result.totalSteps(), result.daysWithData());
            return result;
        });
    }

    @Tool(name = "getSleepData",
          description = "Retrieves user's sleep data for the given date range. Returns information about sleep duration, quality and sleep sessions. " +
                        "PARAMETERS: startDate and endDate must be in ISO-8601 format (YYYY-MM-DD), e.g. '2025-11-24'.")
    public Object getSleepData(String startDate, String endDate, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Fetching sleep data for device {} from {} to {}", maskDeviceId(deviceId), startDate, endDate);

        return validateAndExecuteRangeQuery("getSleepData", startDate, endDate, (start, end) -> {
            var result = sleepFacade.getRangeSummary(deviceId, start, end);
            log.info("Sleep data fetched: {} total minutes over {} days", result.totalSleepMinutes(), result.daysWithData());
            return result;
        });
    }

    @Tool(name = "getWorkoutData",
          description = "Retrieves user's strength training data for the given date range. Returns a list of workouts with exercises, sets and volume. " +
                        "Each workout includes an eventId field that can be used with deleteWorkout. " +
                        "PARAMETERS: startDate and endDate must be in ISO-8601 format (YYYY-MM-DD), e.g. '2025-11-24'.")
    public Object getWorkoutData(String startDate, String endDate, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Fetching workout data for device {} from {} to {}", maskDeviceId(deviceId), startDate, endDate);

        return validateAndExecuteRangeQuery("getWorkoutData", startDate, endDate, (start, end) -> {
            var result = workoutFacade.getWorkoutsByDateRange(deviceId, start, end);
            log.info("Workout data fetched: {} workouts", result.size());
            return result;
        });
    }

    @Tool(name = "getDailySummary",
          description = "Retrieves complete daily summary for a SINGLE day. Contains all data: activity (steps, calories), sleep, heart rate, meals and workouts. " +
                        "Use getDailySummaryRange for multi-day queries (last week, last month). " +
                        "PARAMETER: date must be in ISO-8601 format (YYYY-MM-DD), e.g. '2025-11-24'.")
    public Object getDailySummary(String date, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Fetching daily summary for device {} for date {}", maskDeviceId(deviceId), date);

        return validateAndExecuteSingleDateQuery("getDailySummary", date, localDate -> {
            var result = dailySummaryFacade.getDailySummary(deviceId, localDate);
            if (result.isPresent()) {
                var summary = result.get();
                log.info("Daily summary fetched for {}: steps={}, calories={}, sleep={} min, meals={}, workouts={}",
                    localDate,
                    summary.getTotalSteps(),
                    summary.getActiveCalories(),
                    summary.getTotalSleepMinutes(),
                    summary.getMealCount(),
                    summary.getWorkoutCount()
                );
            } else {
                log.info("Daily summary not found for date {}", localDate);
            }
            return result;
        });
    }

    @Tool(name = "getDailySummaryRange",
          description = "Retrieves aggregated daily summaries for a DATE RANGE (week, month, etc.). " +
                        "Returns totals and averages for: active calories burned, steps, distance, sleep, heart rate, meals. " +
                        "USE THIS for questions about 'last week', 'last month', or any multi-day period. " +
                        "PARAMETERS: startDate and endDate must be in ISO-8601 format (YYYY-MM-DD), e.g. '2025-11-24'.")
    public Object getDailySummaryRange(String startDate, String endDate, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Fetching daily summary range for device {} from {} to {}", maskDeviceId(deviceId), startDate, endDate);

        return validateAndExecuteRangeQuery("getDailySummaryRange", startDate, endDate, (start, end) -> {
            var result = dailySummaryFacade.getRangeSummary(deviceId, start, end);
            log.info("Daily summary range fetched: {} days with data", result.daysWithData());
            return result;
        });
    }

    @Tool(name = "getMealsData",
          description = "Retrieves user's meal data for the given date range. Returns information about calories, macronutrients (protein, fat, carbohydrates), meal types and health ratings. " +
                        "PARAMETERS: startDate and endDate must be in ISO-8601 format (YYYY-MM-DD), e.g. '2025-11-24'.")
    public Object getMealsData(String startDate, String endDate, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Fetching meals data for device {} from {} to {}", maskDeviceId(deviceId), startDate, endDate);

        return validateAndExecuteRangeQuery("getMealsData", startDate, endDate, (start, end) -> {
            var result = mealsFacade.getRangeSummary(deviceId, start, end);
            log.info("Meals data fetched: {} total meals over {} days", result.totalMealCount(), result.daysWithData());
            return result;
        });
    }

    @Tool(name = "getWeightData",
          description = "Retrieves user's weight and body composition data for the given date range. " +
                        "Returns weight, BMI, body fat %, muscle %, hydration, bone mass, BMR, visceral fat level, metabolic age, and trend analysis. " +
                        "PARAMETERS: startDate and endDate must be in ISO-8601 format (YYYY-MM-DD), e.g. '2025-11-24'.")
    public Object getWeightData(String startDate, String endDate, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Fetching weight data for device {} from {} to {}", maskDeviceId(deviceId), startDate, endDate);

        return validateAndExecuteRangeQuery("getWeightData", startDate, endDate, (start, end) -> {
            var result = weightFacade.getRangeSummary(deviceId, start, end);
            log.info("Weight data fetched: {} measurements over {} days", result.measurementCount(), result.daysWithData());
            return result;
        });
    }

    @Tool(name = "getBodyMeasurementsData",
          description = "Retrieves user's body measurements data (dimensions like biceps, waist, chest, thighs, etc.) for the given date range. " +
                        "Returns measurements in centimeters with changes vs previous measurements. " +
                        "Use this for questions about: body dimensions, muscle growth, circumference changes, tape measurements. " +
                        "PARAMETERS: startDate and endDate must be in ISO-8601 format (YYYY-MM-DD), e.g. '2025-11-24'.")
    public Object getBodyMeasurementsData(String startDate, String endDate, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Fetching body measurements data for device {} from {} to {}", maskDeviceId(deviceId), startDate, endDate);

        return validateAndExecuteRangeQuery("getBodyMeasurementsData", startDate, endDate, (start, end) -> {
            var result = bodyMeasurementsFacade.getRangeSummary(deviceId, start, end);
            log.info("Body measurements data fetched: {} measurements over {} days", result.measurementCount(), result.daysWithData());
            return result;
        });
    }

    @Tool(name = "getBodyPartHistory",
          description = "Retrieves measurement history for a SPECIFIC body part for charting/trend analysis. " +
                        "Returns time-series data points with min, max, change, and change percentage. " +
                        "Use this for questions like: 'How have my biceps grown?', 'Show my waist trend', 'Has my chest size increased?'. " +
                        "PARAMETERS: bodyPart must be one of: biceps-left, biceps-right, forearm-left, forearm-right, chest, waist, abdomen, hips, neck, shoulders, thigh-left, thigh-right, calf-left, calf-right. " +
                        "startDate and endDate must be in ISO-8601 format (YYYY-MM-DD), e.g. '2025-11-24'.")
    public Object getBodyPartHistory(String bodyPart, String startDate, String endDate, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Fetching body part history for {} from {} to {}", bodyPart, startDate, endDate);

        return validateAndExecuteRangeQuery("getBodyPartHistory", startDate, endDate, (start, end) -> {
            BodyPart part;
            try {
                part = BodyPart.fromValue(bodyPart);
            } catch (IllegalArgumentException e) {
                return new ToolError("Invalid body part: '" + bodyPart + "'. Valid options: biceps-left, biceps-right, forearm-left, forearm-right, chest, waist, abdomen, hips, neck, shoulders, thigh-left, thigh-right, calf-left, calf-right");
            }

            var result = bodyMeasurementsFacade.getBodyPartHistory(deviceId, part, start, end);
            log.info("Body part history fetched: {} data points", result.dataPoints().size());
            return result;
        });
    }

    @Tool(name = "getEnergyRequirements",
          description = "Retrieves user's daily energy requirements and macro targets for a specific date. " +
                        "Returns target calories, protein/fat/carbs targets, already consumed amounts, and remaining to eat. " +
                        "Use this to answer questions about: recommended calories, macro goals, how much more to eat, nutrition targets. " +
                        "PARAMETER: date must be in ISO-8601 format (YYYY-MM-DD), e.g. '2025-11-24'.")
    public Object getEnergyRequirements(String date, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Fetching energy requirements for device {} for date {}", maskDeviceId(deviceId), date);

        return validateAndExecuteSingleDateQuery("getEnergyRequirements", date, localDate -> {
            var result = mealsFacade.getEnergyRequirements(deviceId, localDate);
            log.info("Energy requirements fetched: {}", result.isPresent() ? "found" : "not available");
            return result.<Object>map(r -> r)
                    .orElseGet(() -> new ToolError("Energy requirements not available. Weight data may be missing."));
        });
    }

    @Tool(name = "getMealsDailyDetail",
          description = "Retrieves detailed list of individual meals for a specific day, including eventId for each meal. " +
                        "Use this BEFORE updateMeal or deleteMeal to get the eventId of the meal to modify. " +
                        "Returns each meal with: eventId, title, mealType, calories, protein, fat, carbs, healthRating. " +
                        "PARAMETER: date must be in ISO-8601 format (YYYY-MM-DD), e.g. '2025-11-24'.")
    public Object getMealsDailyDetail(String date, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Fetching meals daily detail for device {} for date {}", maskDeviceId(deviceId), date);

        return validateAndExecuteSingleDateQuery("getMealsDailyDetail", date, localDate -> {
            var result = mealsFacade.getDailyDetail(deviceId, localDate);
            log.info("Meals daily detail fetched: {} meals for {}", result.totalMealCount(), localDate);
            return result;
        });
    }

    @Tool(name = "searchMealCatalog",
          description = "Searches the user's personal meal catalog for products by name. " +
                        "The catalog auto-learns from meal imports and recordings. " +
                        "Use this BEFORE recording a meal when user mentions a product by name - if found, use exact nutritional values from catalog. " +
                        "Returns matching products with nutritional values (calories, protein, fat, carbs) and usage count. " +
                        "PARAMETER: query (String, required) - product name to search for, e.g. 'Skyr', 'baton proteinowy'.")
    public Object searchMealCatalog(String query, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Searching meal catalog for device {}: query='{}'", maskDeviceId(deviceId), sanitizeForLog(query));

        var sample = aiMetrics.startTimer();
        try {
            if (query == null || query.isBlank()) {
                aiMetrics.recordToolCall("searchMealCatalog", sample, "validation_error");
                return new ToolError("Query cannot be empty. Please provide a product name to search for.");
            }
            if (query.length() > 200) {
                aiMetrics.recordToolCall("searchMealCatalog", sample, "validation_error");
                return new ToolError("Query is too long (max 200 characters).");
            }

            var results = mealCatalogFacade.searchProducts(deviceId, query, 10);
            log.info("Meal catalog search returned {} results for query '{}'", results.size(), sanitizeForLog(query));
            aiMetrics.recordToolCall("searchMealCatalog", sample, "success");

            if (results.isEmpty()) {
                return new ToolError("No products found matching '" + sanitizeForLog(query) + "' in your catalog. You can estimate the values yourself.");
            }
            return results;
        } catch (Exception e) {
            log.error("Error searching meal catalog", e);
            aiMetrics.recordToolCall("searchMealCatalog", sample, "error");
            return new ToolError("Unable to search meal catalog. Please estimate the values yourself.");
        }
    }

    // ==================== MEDICAL EXAM READ TOOLS ====================

    @Tool(name = "getMedicalExams",
          description = "Retrieves the user's medical examinations with optional filters. " +
                        "Use this to list exams by specialty, type, date range, source, or to find abnormal results. " +
                        "PARAMETERS: specialty (String, optional) - e.g. 'HEMATOLOGY', 'CARDIOLOGY'. " +
                        "examType (String, optional) - exam type code, e.g. 'MORPHOLOGY', 'LIPID_PANEL'. " +
                        "startDate and endDate (String, optional) - ISO-8601 format (YYYY-MM-DD). " +
                        "query (String, optional) - text search in exam title or laboratory. " +
                        "abnormalOnly (String, optional) - 'true' to return only exams with abnormal results. " +
                        "source (String, optional) - provenance filter: MCP_IMPORT, UI_AI_PARSE, MANUAL, DEVICE_SYNC, LAB_XML, UNKNOWN.")
    public Object getMedicalExams(String specialty, String examType, String startDate, String endDate,
                                  String query, String abnormalOnly, String source, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("getMedicalExams called - deviceId: {}, specialty: {}, examType: {}, source: {}",
                maskDeviceId(deviceId), sanitizeForLog(specialty), sanitizeForLog(examType), sanitizeForLog(source));
        var sample = aiMetrics.startTimer();

        var fromResult = parseOptionalDate(startDate);
        if (fromResult instanceof ToolError error) {
            aiMetrics.recordToolCall("getMedicalExams", sample, "validation_error");
            return error;
        }
        var toResult = parseOptionalDate(endDate);
        if (toResult instanceof ToolError error) {
            aiMetrics.recordToolCall("getMedicalExams", sample, "validation_error");
            return error;
        }

        try {
            var from = fromResult != null ? (LocalDate) fromResult : null;
            var to = toResult != null ? (LocalDate) toResult : null;
            var specialtyParam = specialty != null && !specialty.isBlank() ? specialty : null;
            var examTypeParam = examType != null && !examType.isBlank() ? examType : null;
            var queryParam = query != null && !query.isBlank() ? query : null;
            var sourceParam = source != null && !source.isBlank() ? source : null;
            Boolean abnormal = abnormalOnly != null && !abnormalOnly.isBlank() ? "true".equalsIgnoreCase(abnormalOnly) : null;

            var result = medicalExamsFacade.listExaminations(
                    deviceId, specialtyParam, examTypeParam, from, to, queryParam, abnormal, sourceParam);
            log.info("getMedicalExams returned {} exams", result.size());
            aiMetrics.recordToolCall("getMedicalExams", sample, "success");
            return result;
        } catch (IllegalArgumentException e) {
            log.warn("Validation error in getMedicalExams: {}", e.getMessage());
            aiMetrics.recordToolCall("getMedicalExams", sample, "validation_error");
            return new ToolError(e.getMessage());
        } catch (Exception e) {
            log.error("Error in getMedicalExams", e);
            aiMetrics.recordToolCall("getMedicalExams", sample, "error");
            return new ToolError("Unable to retrieve medical exams. Please try again later.");
        }
    }

    @Tool(name = "getMedicalExamDetail",
          description = "Retrieves full raw detail of a single medical examination, including all lab results and provenance. " +
                        "Legacy AI-generated conclusions are redacted (conclusions=null, conclusionsSource='AI_GENERATED'). " +
                        "Use getMedicalExams first to find the exam ID. " +
                        "PARAMETER: examId (String, required) - UUID of the examination.")
    public Object getMedicalExamDetail(String examId, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("getMedicalExamDetail called - deviceId: {}, examId: {}", maskDeviceId(deviceId), sanitizeForLog(examId));
        var sample = aiMetrics.startTimer();

        if (examId == null || examId.isBlank()) {
            aiMetrics.recordToolCall("getMedicalExamDetail", sample, "validation_error");
            return new ToolError("examId cannot be empty. Please provide a valid UUID.");
        }

        UUID parsedId;
        try {
            parsedId = UUID.fromString(examId.trim());
        } catch (IllegalArgumentException e) {
            aiMetrics.recordToolCall("getMedicalExamDetail", sample, "validation_error");
            return new ToolError("Invalid examId: '" + sanitizeForLog(examId) + "'. Must be a valid UUID.");
        }

        try {
            var result = medicalExamsFacade.getExamination(deviceId, parsedId).withRedactedAiConclusions();
            log.info("getMedicalExamDetail returned exam: {}", result.id());
            aiMetrics.recordToolCall("getMedicalExamDetail", sample, "success");
            return result;
        } catch (Exception e) {
            log.error("Error in getMedicalExamDetail for examId: {}", sanitizeForLog(examId), e);
            aiMetrics.recordToolCall("getMedicalExamDetail", sample, "error");
            return new ToolError(mapExamReadErrorMessage(e));
        }
    }

    @Tool(name = "getMedicalExamHistory",
          description = "Retrieves history of a specific exam type over time. " +
                        "Use this to compare results across multiple instances of the same exam type, e.g. all morphology results. " +
                        "PARAMETERS: examTypeCode (String, required) - e.g. 'MORPHOLOGY', 'LIPIDOGRAM', 'TSH'. " +
                        "startDate and endDate (String, optional) - ISO-8601 format (YYYY-MM-DD).")
    public Object getMedicalExamHistory(String examTypeCode, String startDate, String endDate, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("getMedicalExamHistory called - deviceId: {}, examType: {}", maskDeviceId(deviceId), sanitizeForLog(examTypeCode));
        var sample = aiMetrics.startTimer();

        if (examTypeCode == null || examTypeCode.isBlank()) {
            aiMetrics.recordToolCall("getMedicalExamHistory", sample, "validation_error");
            return new ToolError("examTypeCode cannot be empty.");
        }

        var fromResult = parseOptionalDate(startDate);
        if (fromResult instanceof ToolError error) {
            aiMetrics.recordToolCall("getMedicalExamHistory", sample, "validation_error");
            return error;
        }
        var toResult = parseOptionalDate(endDate);
        if (toResult instanceof ToolError error) {
            aiMetrics.recordToolCall("getMedicalExamHistory", sample, "validation_error");
            return error;
        }

        try {
            var result = medicalExamsFacade.getExaminationHistory(deviceId, examTypeCode,
                    fromResult != null ? (LocalDate) fromResult : null,
                    toResult != null ? (LocalDate) toResult : null);
            log.info("getMedicalExamHistory returned {} exams for type {}", result.size(), sanitizeForLog(examTypeCode));
            aiMetrics.recordToolCall("getMedicalExamHistory", sample, "success");
            return result;
        } catch (Exception e) {
            log.error("Error in getMedicalExamHistory for type: {}", sanitizeForLog(examTypeCode), e);
            aiMetrics.recordToolCall("getMedicalExamHistory", sample, "error");
            return new ToolError("Unable to retrieve examination history. Please try again later.");
        }
    }

    @Tool(name = "getMarkerTrend",
          description = "Retrieves trend data for a specific lab marker over time. " +
                        "Use this to analyze changes in a single lab result value, e.g. 'Is my cholesterol increasing?'. " +
                        "PARAMETERS: markerCode (String, required) - lab marker code, e.g. 'WBC', 'CHOLESTEROL_TOTAL', 'GLUCOSE', 'TSH'. " +
                        "startDate and endDate (String, optional) - ISO-8601 format (YYYY-MM-DD).")
    public Object getMarkerTrend(String markerCode, String startDate, String endDate, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("getMarkerTrend called - deviceId: {}, marker: {}", maskDeviceId(deviceId), sanitizeForLog(markerCode));
        var sample = aiMetrics.startTimer();

        if (markerCode == null || markerCode.isBlank()) {
            aiMetrics.recordToolCall("getMarkerTrend", sample, "validation_error");
            return new ToolError("markerCode cannot be empty.");
        }

        var fromResult = parseOptionalDate(startDate);
        if (fromResult instanceof ToolError error) {
            aiMetrics.recordToolCall("getMarkerTrend", sample, "validation_error");
            return error;
        }
        var toResult = parseOptionalDate(endDate);
        if (toResult instanceof ToolError error) {
            aiMetrics.recordToolCall("getMarkerTrend", sample, "validation_error");
            return error;
        }

        try {
            var result = medicalExamsFacade.getMarkerTrend(deviceId, markerCode,
                    fromResult != null ? (LocalDate) fromResult : null,
                    toResult != null ? (LocalDate) toResult : null);
            log.info("getMarkerTrend returned {} data points for marker {}", result.dataPoints().size(), sanitizeForLog(markerCode));
            aiMetrics.recordToolCall("getMarkerTrend", sample, "success");
            return result;
        } catch (Exception e) {
            log.error("Error in getMarkerTrend for marker: {}", sanitizeForLog(markerCode), e);
            aiMetrics.recordToolCall("getMarkerTrend", sample, "error");
            return new ToolError("Unable to retrieve marker trend. Please try again later.");
        }
    }

    @Tool(name = "getHealthPillars",
          description = "Retrieves the user's raw health pillar snapshots grouped by body system " +
                        "(CIRCULATORY, DIGESTIVE, METABOLISM, BLOOD_IMMUNITY, VITAMINS_MINERALS), " +
                        "returning latest marker facts with dates and flags (no numeric health scores or AI insights).")
    public Object getHealthPillars(ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("getHealthPillars called - deviceId: {}", maskDeviceId(deviceId));
        var sample = aiMetrics.startTimer();

        try {
            var result = medicalExamsFacade.getHealthPillars(deviceId);
            log.info("getHealthPillars returned {} pillars", result.pillars().size());
            aiMetrics.recordToolCall("getHealthPillars", sample, "success");
            return result;
        } catch (Exception e) {
            log.error("Error in getHealthPillars", e);
            aiMetrics.recordToolCall("getHealthPillars", sample, "error");
            return new ToolError("Unable to retrieve health pillars. Please try again later.");
        }
    }

    @Tool(name = "getHealthPillarDetail",
          description = "Retrieves detailed information for a specific health pillar, including sections and individual marker results. " +
                        "PARAMETER: pillarCode (String, required) - one of: CIRCULATORY, DIGESTIVE, METABOLISM, BLOOD_IMMUNITY, VITAMINS_MINERALS.")
    public Object getHealthPillarDetail(String pillarCode, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("getHealthPillarDetail called - deviceId: {}, pillar: {}", maskDeviceId(deviceId), sanitizeForLog(pillarCode));
        var sample = aiMetrics.startTimer();

        if (pillarCode == null || pillarCode.isBlank()) {
            aiMetrics.recordToolCall("getHealthPillarDetail", sample, "validation_error");
            return new ToolError("pillarCode cannot be empty. Valid values: CIRCULATORY, DIGESTIVE, METABOLISM, BLOOD_IMMUNITY, VITAMINS_MINERALS.");
        }

        try {
            var result = medicalExamsFacade.getHealthPillarDetail(deviceId, pillarCode);
            aiMetrics.recordToolCall("getHealthPillarDetail", sample, "success");
            return result;
        } catch (Exception e) {
            log.error("Error in getHealthPillarDetail for pillar: {}", sanitizeForLog(pillarCode), e);
            aiMetrics.recordToolCall("getHealthPillarDetail", sample, "error");
            return new ToolError(mapExamReadErrorMessage(e));
        }
    }

    @Tool(name = "getAvailableExamTypes",
          description = "Retrieves all available medical examination type definitions. " +
                        "Returns exam type codes, Polish names, categories (LAB_TEST, IMAGING, etc.), and associated specialties. " +
                        "Use this when you need to know what exam types are supported or to find the correct examTypeCode.")
    public Object getAvailableExamTypes(ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("getAvailableExamTypes called - deviceId: {}", maskDeviceId(deviceId));
        var sample = aiMetrics.startTimer();

        try {
            var result = medicalExamsFacade.getExamTypes();
            log.info("getAvailableExamTypes returned {} exam types", result.size());
            aiMetrics.recordToolCall("getAvailableExamTypes", sample, "success");
            return result;
        } catch (Exception e) {
            log.error("Error in getAvailableExamTypes", e);
            aiMetrics.recordToolCall("getAvailableExamTypes", sample, "error");
            return new ToolError("Unable to retrieve exam types. Please try again later.");
        }
    }

    // ==================== MUTATION TOOLS ====================

    @Tool(name = "recordMeal",
          description = "Records a new meal for the user. Use when user tells you what they ate. " +
                        "You can estimate macronutrients if user doesn't provide exact values (but tell the user you estimated). " +
                        "PARAMETERS: " +
                        "title (String, required) - name/description of the meal, e.g. 'Chicken with rice'. " +
                        "mealType (String, required) - one of: BREAKFAST, BRUNCH, LUNCH, DINNER, SNACK, DESSERT, DRINK. " +
                        "caloriesKcal (String, required) - calories in kcal, e.g. '500'. " +
                        "proteinGrams (String, required) - protein in grams, e.g. '40'. " +
                        "fatGrams (String, required) - fat in grams, e.g. '15'. " +
                        "carbohydratesGrams (String, required) - carbohydrates in grams, e.g. '55'. " +
                        "healthRating (String, required) - one of: VERY_HEALTHY, HEALTHY, NEUTRAL, UNHEALTHY, VERY_UNHEALTHY. " +
                        "occurredAt (String, optional) - ISO-8601 UTC timestamp, e.g. '2025-11-24T12:30:00Z'. If not provided, defaults to now.")
    public Object recordMeal(String title, String mealType, String caloriesKcal, String proteinGrams,
                             String fatGrams, String carbohydratesGrams, String healthRating,
                             String occurredAt, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Recording meal for device {}: {}", maskDeviceId(deviceId), sanitizeForLog(title));

        return validateAndExecuteMutation("recordMeal", () -> {
            validateTitle(title);
            var parsedMealType = parseEnum(MealType.class, mealType, "mealType");
            var parsedHealthRating = parseEnum(HealthRating.class, healthRating, "healthRating");
            var parsedCalories = parseNonNegativeInt(caloriesKcal, "caloriesKcal");
            var parsedProtein = parseNonNegativeInt(proteinGrams, "proteinGrams");
            var parsedFat = parseNonNegativeInt(fatGrams, "fatGrams");
            var parsedCarbs = parseNonNegativeInt(carbohydratesGrams, "carbohydratesGrams");
            var parsedOccurredAt = occurredAt != null && !occurredAt.isBlank() ? parseInstant(occurredAt, "occurredAt") : null;
            if (parsedOccurredAt != null && parsedOccurredAt.isAfter(Instant.now())) {
                parsedOccurredAt = Instant.now();
            }

            var request = new RecordMealRequest(title, parsedMealType, parsedCalories,
                    parsedProtein, parsedFat, parsedCarbs, parsedHealthRating, parsedOccurredAt);

            var result = mealsFacade.recordMeal(deviceId, request);
            log.info("Meal recorded: eventId={}, title={}", result.eventId(), sanitizeForLog(title));
            saveToCatalogQuietly(deviceId, title, parsedMealType.name(), parsedCalories,
                    parsedProtein, parsedFat, parsedCarbs, parsedHealthRating.name());
            return new MutationSuccess("Meal recorded successfully", result);
        });
    }

    @Tool(name = "updateMeal",
          description = "Updates an existing meal. Use getMealsDailyDetail first to get the eventId. " +
                        "PARAMETERS: " +
                        "eventId (String, required) - the eventId of the meal to update (from getMealsDailyDetail). " +
                        "title (String, required) - new name/description of the meal. " +
                        "mealType (String, required) - one of: BREAKFAST, BRUNCH, LUNCH, DINNER, SNACK, DESSERT, DRINK. " +
                        "caloriesKcal (String, required) - new calories in kcal. " +
                        "proteinGrams (String, required) - new protein in grams. " +
                        "fatGrams (String, required) - new fat in grams. " +
                        "carbohydratesGrams (String, required) - new carbohydrates in grams. " +
                        "healthRating (String, required) - one of: VERY_HEALTHY, HEALTHY, NEUTRAL, UNHEALTHY, VERY_UNHEALTHY.")
    public Object updateMeal(String eventId, String title, String mealType, String caloriesKcal,
                             String proteinGrams, String fatGrams, String carbohydratesGrams,
                             String healthRating, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Updating meal {} for device {}", sanitizeForLog(eventId), maskDeviceId(deviceId));

        return validateAndExecuteMutation("updateMeal", () -> {
            validateEventId(eventId);
            validateTitle(title);
            var parsedMealType = parseEnum(MealType.class, mealType, "mealType");
            var parsedHealthRating = parseEnum(HealthRating.class, healthRating, "healthRating");
            var parsedCalories = parseNonNegativeInt(caloriesKcal, "caloriesKcal");
            var parsedProtein = parseNonNegativeInt(proteinGrams, "proteinGrams");
            var parsedFat = parseNonNegativeInt(fatGrams, "fatGrams");
            var parsedCarbs = parseNonNegativeInt(carbohydratesGrams, "carbohydratesGrams");

            var request = new UpdateMealRequest(title, parsedMealType, parsedCalories,
                    parsedProtein, parsedFat, parsedCarbs, parsedHealthRating, null);

            var result = mealsFacade.updateMeal(deviceId, eventId, request);
            log.info("Meal updated: eventId={}", result.eventId());
            return new MutationSuccess("Meal updated successfully", result);
        });
    }

    @Tool(name = "deleteMeal",
          description = "Deletes a meal. Use getMealsDailyDetail first to get the eventId. " +
                        "IMPORTANT: Always confirm with the user before deleting. " +
                        "PARAMETER: eventId (String, required) - the eventId of the meal to delete.")
    public Object deleteMeal(String eventId, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Deleting meal {} for device {}", sanitizeForLog(eventId), maskDeviceId(deviceId));

        return validateAndExecuteMutation("deleteMeal", () -> {
            validateEventId(eventId);
            mealsFacade.deleteMeal(deviceId, eventId);
            log.info("Meal deleted: eventId={}", sanitizeForLog(eventId));
            return new MutationSuccess("Meal deleted successfully", null);
        });
    }

    @Tool(name = "recordWeight",
          description = "Records a weight measurement for the user, optionally with full body composition from a smart scale (e.g. a scale app screenshot). " +
                        "PARAMETERS: " +
                        "weightKg (String, required) - weight in kilograms, e.g. '82.5'. Must be between 1 and 500. " +
                        "measuredAt (String, optional) - ISO-8601 UTC timestamp, e.g. '2025-11-24T07:00:00Z'. If not provided, defaults to now. " +
                        "bodyCompositionJson (String, optional) - JSON object with any subset of: " +
                        "score (int 0-100), bmi, bodyFatPercent, musclePercent, hydrationPercent, boneMassKg, bmrKcal (int), " +
                        "visceralFatLevel (int 1-59), subcutaneousFatPercent, proteinPercent, metabolicAge (int), idealWeightKg, " +
                        "weightControlKg (negative = need to lose), fatMassKg, leanBodyMassKg, muscleMassKg, proteinMassKg, bodyType (String, e.g. 'STANDARD'). " +
                        "Example: '{\"bodyFatPercent\":19.5,\"musclePercent\":53.2,\"visceralFatLevel\":9,\"bmrKcal\":1720}'")
    public Object recordWeight(String weightKg, String measuredAt, String bodyCompositionJson, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Recording weight for device {}", maskDeviceId(deviceId));

        return validateAndExecuteMutation("recordWeight", () -> {
            var parsedWeight = parsePositiveBigDecimal(weightKg, "weightKg");
            if (parsedWeight.compareTo(BigDecimal.ONE) < 0 || parsedWeight.compareTo(new BigDecimal("500")) > 0) {
                throw new IllegalArgumentException("weightKg must be between 1 and 500");
            }

            var timestamp = measuredAt != null && !measuredAt.isBlank()
                    ? parseInstant(measuredAt, "measuredAt")
                    : Instant.now();
            var bc = parseBodyComposition(bodyCompositionJson);

            var measurementId = "assistant-weight-" + UUID.randomUUID();
            var payload = new WeightMeasurementPayload(
                    measurementId, timestamp, bc.score(), parsedWeight,
                    bc.bmi(), bc.bodyFatPercent(), bc.musclePercent(), bc.hydrationPercent(), bc.boneMassKg(),
                    bc.bmrKcal(), bc.visceralFatLevel(), bc.subcutaneousFatPercent(), bc.proteinPercent(), bc.metabolicAge(),
                    bc.idealWeightKg(), bc.weightControlKg(), bc.fatMassKg(), bc.leanBodyMassKg(), bc.muscleMassKg(),
                    bc.proteinMassKg(), bc.bodyType(), "ASSISTANT"
            );

            var idempotencyKey = deviceId + "|weight|" + measurementId;
            var command = new StoreHealthEventsCommand(
                    List.of(new StoreHealthEventsCommand.EventEnvelope(
                            new IdempotencyKey(idempotencyKey),
                            "WeightMeasurementRecorded.v1",
                            timestamp,
                            payload
                    )),
                    new DeviceId(deviceId)
            );

            var result = healthEventsFacade.storeHealthEvents(command);
            validateStoreResult(result, "weight measurement");

            log.info("Weight recorded: {} kg", parsedWeight);
            return new MutationSuccess("Weight measurement recorded: " + parsedWeight + " kg",
                    new WeightRecordResult(result.results().getFirst().eventId().value(), parsedWeight, timestamp));
        });
    }

    @Tool(name = "recordWorkout",
          description = "Records a strength training workout. " +
                        "PARAMETERS: " +
                        "performedAt (String, required) - ISO-8601 UTC timestamp when workout was performed, e.g. '2025-11-24T18:00:00Z'. " +
                        "note (String, optional) - workout note/description, e.g. 'Chest and triceps'. " +
                        "exercisesJson (String, required) - JSON array of exercises. Each exercise must have: " +
                        "name (String), orderInWorkout (int), sets (array of {setNumber, weightKg, reps, isWarmup}). " +
                        "Example: '[{\"name\":\"Bench Press\",\"orderInWorkout\":1,\"sets\":[{\"setNumber\":1,\"weightKg\":80.0,\"reps\":10,\"isWarmup\":false}]}]'")
    public Object recordWorkout(String performedAt, String note, String exercisesJson, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Recording workout for device {} at {}", maskDeviceId(deviceId), sanitizeForLog(performedAt));

        return validateAndExecuteMutation("recordWorkout", () -> {
            var timestamp = parseInstant(performedAt, "performedAt");
            validateWorkoutTimestamp(timestamp);

            List<WorkoutPayload.Exercise> exercises;
            try {
                exercises = objectMapper.readValue(exercisesJson,
                        objectMapper.getTypeFactory().constructCollectionType(List.class, WorkoutPayload.Exercise.class));
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid exercisesJson format. Please provide a valid JSON array of exercises.", e);
            }

            if (exercises.isEmpty()) {
                throw new IllegalArgumentException("exercises cannot be empty");
            }

            var workoutId = "assistant-workout-" + UUID.randomUUID();
            var payload = new WorkoutPayload(workoutId, timestamp, "ASSISTANT", note, exercises);

            var idempotencyKey = deviceId + "|workout|" + workoutId;
            var command = new StoreHealthEventsCommand(
                    List.of(new StoreHealthEventsCommand.EventEnvelope(
                            new IdempotencyKey(idempotencyKey),
                            "WorkoutRecorded.v1",
                            timestamp,
                            payload
                    )),
                    new DeviceId(deviceId)
            );

            var result = healthEventsFacade.storeHealthEvents(command);
            validateStoreResult(result, "workout");

            int totalSets = exercises.stream().mapToInt(e -> e.sets().size()).sum();
            log.info("Workout recorded: {} exercises, {} sets", exercises.size(), totalSets);
            return new MutationSuccess("Workout recorded successfully with " + exercises.size() + " exercises and " + totalSets + " sets",
                    new WorkoutRecordResult(result.results().getFirst().eventId().value(), workoutId, timestamp, exercises.size(), totalSets));
        });
    }

    @Tool(name = "deleteWorkout",
          description = "Deletes a workout. Use getWorkoutData first to find the workout and its eventId. " +
                        "IMPORTANT: Always confirm with the user before deleting. " +
                        "PARAMETER: eventId (String, required) - the eventId of the workout to delete (from getWorkoutData response).")
    public Object deleteWorkout(String eventId, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Deleting workout {} for device {}", sanitizeForLog(eventId), maskDeviceId(deviceId));

        return validateAndExecuteMutation("deleteWorkout", () -> {
            validateEventId(eventId);
            workoutFacade.deleteWorkout(deviceId, eventId);
            log.info("Workout deleted: eventId={}", sanitizeForLog(eventId));
            return new MutationSuccess("Workout deleted successfully", null);
        });
    }

    // ==================== ROUTINE (WORKOUT PLAN) TOOLS ====================

    @Tool(name = "getExerciseCatalog",
          description = "Returns the full list of available exercises that can be used when creating or updating workout routines. " +
                        "Each exercise has an id (use this when creating routines), name, primaryMuscle, and muscles. " +
                        "Call this before createWorkoutRoutine or updateWorkoutRoutine to find correct exercise IDs.")
    public Object getExerciseCatalog(ToolContext toolContext) {
        log.info("Fetching exercise catalog for device {}", maskDeviceId(getDeviceId(toolContext)));
        return validateAndExecuteMutation("getExerciseCatalog", () -> {
            var exercises = workoutFacade.getAllExercises();
            log.info("Exercise catalog fetched: {} exercises", exercises.size());
            return new ExerciseCatalogResult(exercises);
        });
    }

    @Tool(name = "getWorkoutRoutines",
          description = "Returns all workout routines (training plans) saved for the user. " +
                        "Each routine has: id (UUID), name, description, colorTheme, createdAt, exerciseCount. " +
                        "Use getWorkoutRoutineDetail(routineId) to see the full exercise list for a specific routine.")
    public Object getWorkoutRoutines(ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Fetching workout routines for device {}", maskDeviceId(deviceId));
        return validateAndExecuteMutation("getWorkoutRoutines", () -> {
            var routines = workoutFacade.getRoutines(deviceId);
            log.info("Routines fetched: {} routines", routines.size());
            return new RoutineListResult(routines);
        });
    }

    @Tool(name = "getWorkoutRoutineDetail",
          description = "Returns full details of a specific workout routine including all exercises. " +
                        "PARAMETER: routineId (String, required) - UUID of the routine (from getWorkoutRoutines response).")
    public Object getWorkoutRoutineDetail(String routineId, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Fetching routine {} for device {}", sanitizeForLog(routineId), maskDeviceId(deviceId));
        return validateAndExecuteMutation("getWorkoutRoutineDetail", () -> {
            UUID id;
            try {
                id = UUID.fromString(routineId);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Invalid routineId: '" + sanitizeForLog(routineId) + "'. Must be a valid UUID.", e);
            }
            return workoutFacade.getRoutine(id, deviceId)
                    .orElseThrow(() -> new IllegalArgumentException("Routine not found: " + sanitizeForLog(routineId)));
        });
    }

    @Tool(name = "createWorkoutRoutine",
          description = "Creates a new workout routine (training plan) with exercises. " +
                        "Call getExerciseCatalog first to find valid exercise IDs. " +
                        "PARAMETERS: " +
                        "name (String, required) - routine name, max 100 chars. " +
                        "description (String, optional) - routine description. " +
                        "colorTheme (String, optional) - CSS class, e.g. 'bg-blue-500', 'bg-red-500', 'bg-green-500'. Defaults to 'bg-indigo-500'. " +
                        "exercisesJson (String, required) - JSON array of exercises. Each must have: " +
                        "exerciseId (String from catalog), orderIndex (int, starts at 1), defaultSets (int, default 3), notes (String, optional). " +
                        "Example: '[{\"exerciseId\":\"chest_1\",\"orderIndex\":1,\"defaultSets\":4,\"notes\":\"Focus on form\"},{\"exerciseId\":\"back_1\",\"orderIndex\":2,\"defaultSets\":3}]'")
    public Object createWorkoutRoutine(String name, String description, String colorTheme,
                                       String exercisesJson, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Creating routine '{}' for device {}", sanitizeForLog(name), maskDeviceId(deviceId));

        return validateAndExecuteMutation("createWorkoutRoutine", () -> {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("name is required and cannot be blank.");
            }
            if (name.trim().length() > 100) {
                throw new IllegalArgumentException("name must be at most 100 characters.");
            }
            var exercises = parseRoutineExercises(exercisesJson);
            var request = new com.healthassistant.workout.api.dto.RoutineRequest(name.trim(), description, colorTheme, exercises);
            var response = workoutFacade.createRoutine(request, deviceId);
            log.info("Routine created: id={}, name='{}'", response.id(), sanitizeForLog(response.name()));
            return new MutationSuccess("Routine '" + response.name() + "' created successfully",
                    new RoutineCreateResult(response.id().toString()));
        });
    }

    @Tool(name = "updateWorkoutRoutine",
          description = "Updates an existing workout routine. Replaces all exercises with the new list. " +
                        "PARAMETERS: " +
                        "routineId (String, required) - UUID of the routine to update (from getWorkoutRoutines). " +
                        "name (String, required) - new routine name, max 100 chars. " +
                        "description (String, optional) - new description. " +
                        "colorTheme (String, optional) - CSS class, e.g. 'bg-blue-500'. " +
                        "exercisesJson (String, required) - JSON array of exercises (same format as createWorkoutRoutine).")
    public Object updateWorkoutRoutine(String routineId, String name, String description,
                                       String colorTheme, String exercisesJson, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Updating routine {} for device {}", sanitizeForLog(routineId), maskDeviceId(deviceId));

        return validateAndExecuteMutation("updateWorkoutRoutine", () -> {
            UUID id;
            try {
                id = UUID.fromString(routineId);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Invalid routineId: '" + sanitizeForLog(routineId) + "'. Must be a valid UUID.", e);
            }
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("name is required and cannot be blank.");
            }
            if (name.trim().length() > 100) {
                throw new IllegalArgumentException("name must be at most 100 characters.");
            }
            var exercises = parseRoutineExercises(exercisesJson);
            var request = new com.healthassistant.workout.api.dto.RoutineRequest(name.trim(), description, colorTheme, exercises);
            return workoutFacade.updateRoutine(id, request, deviceId)
                    .map(response -> {
                        log.info("Routine updated: id={}", id);
                        return (Object) new MutationSuccess("Routine '" + response.name() + "' updated successfully", null);
                    })
                    .orElseThrow(() -> new IllegalArgumentException("Routine not found: " + sanitizeForLog(routineId)));
        });
    }

    @Tool(name = "deleteWorkoutRoutine",
          description = "Deletes a workout routine. IMPORTANT: Always confirm with the user before deleting. " +
                        "PARAMETER: routineId (String, required) - UUID of the routine to delete (from getWorkoutRoutines).")
    public Object deleteWorkoutRoutine(String routineId, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Deleting routine {} for device {}", sanitizeForLog(routineId), maskDeviceId(deviceId));

        return validateAndExecuteMutation("deleteWorkoutRoutine", () -> {
            UUID id;
            try {
                id = UUID.fromString(routineId);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Invalid routineId: '" + sanitizeForLog(routineId) + "'. Must be a valid UUID.", e);
            }
            if (!workoutFacade.deleteRoutine(id, deviceId)) {
                throw new IllegalArgumentException("Routine not found: " + sanitizeForLog(routineId));
            }
            log.info("Routine deleted: id={}", id);
            return new MutationSuccess("Routine deleted successfully", null);
        });
    }

    private List<com.healthassistant.workout.api.dto.RoutineExerciseRequest> parseRoutineExercises(String exercisesJson) {
        List<com.healthassistant.workout.api.dto.RoutineExerciseRequest> exercises;
        try {
            exercises = objectMapper.readValue(exercisesJson,
                    objectMapper.getTypeFactory().constructCollectionType(
                            List.class, com.healthassistant.workout.api.dto.RoutineExerciseRequest.class));
        } catch (Exception e) {
            throw new IllegalArgumentException(
                    "Invalid exercisesJson format. Expected JSON array like: " +
                    "[{\"exerciseId\":\"chest_1\",\"orderIndex\":1,\"defaultSets\":3}]", e);
        }
        if (exercises.isEmpty()) {
            throw new IllegalArgumentException("exercises list cannot be empty. Provide at least one exercise.");
        }
        return exercises;
    }

    @Tool(name = "recordSleep",
          description = "Records a sleep session for the user. " +
                        "PARAMETERS: " +
                        "sleepStart (String, required) - ISO-8601 UTC timestamp when sleep started, e.g. '2025-11-23T23:00:00Z'. " +
                        "sleepEnd (String, required) - ISO-8601 UTC timestamp when sleep ended, e.g. '2025-11-24T07:00:00Z'. Must be after sleepStart.")
    public Object recordSleep(String sleepStart, String sleepEnd, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Recording sleep for device {}", maskDeviceId(deviceId));

        return validateAndExecuteMutation("recordSleep", () -> {
            var parsedStart = parseInstant(sleepStart, "sleepStart");
            var parsedEnd = parseInstant(sleepEnd, "sleepEnd");

            if (!parsedEnd.isAfter(parsedStart)) {
                throw new IllegalArgumentException("sleepEnd must be after sleepStart");
            }

            var totalMinutes = (int) Duration.between(parsedStart, parsedEnd).toMinutes();
            if (totalMinutes > 1440) {
                throw new IllegalArgumentException("Sleep session cannot exceed 24 hours (1440 minutes)");
            }
            var sleepId = "assistant-sleep-" + UUID.randomUUID();

            var payload = new SleepSessionPayload(sleepId, parsedStart, parsedEnd, totalMinutes, "ASSISTANT");

            var idempotencyKey = deviceId + "|sleep|" + sleepId;
            var command = new StoreHealthEventsCommand(
                    List.of(new StoreHealthEventsCommand.EventEnvelope(
                            new IdempotencyKey(idempotencyKey),
                            "SleepSessionRecorded.v1",
                            parsedEnd,
                            payload
                    )),
                    new DeviceId(deviceId)
            );

            var result = healthEventsFacade.storeHealthEvents(command);
            validateStoreResult(result, "sleep session");

            log.info("Sleep recorded: {} minutes", totalMinutes);
            return new MutationSuccess("Sleep session recorded: " + totalMinutes + " minutes (" + totalMinutes / 60 + "h " + totalMinutes % 60 + "min)",
                    new SleepRecordResult(result.results().getFirst().eventId().value(), parsedStart, parsedEnd, totalMinutes));
        });
    }

    @Tool(name = "recordBodyMeasurement",
          description = "Records a new body measurement (dimensions like biceps, waist, chest, etc.). " +
                        "PARAMETERS: measuredAt (String, optional) - ISO-8601 UTC timestamp, defaults to now. " +
                        "All body part params are optional Strings in cm (must provide at least one): " +
                        "bicepsLeftCm, bicepsRightCm, forearmLeftCm, forearmRightCm, chestCm, waistCm, abdomenCm, hipsCm, neckCm, shouldersCm, thighLeftCm, thighRightCm, calfLeftCm, calfRightCm. " +
                        "notes (String, optional) - additional notes.")
    public Object recordBodyMeasurement(String measuredAt, String bicepsLeftCm, String bicepsRightCm,
            String forearmLeftCm, String forearmRightCm, String chestCm, String waistCm,
            String abdomenCm, String hipsCm, String neckCm, String shouldersCm,
            String thighLeftCm, String thighRightCm, String calfLeftCm, String calfRightCm,
            String notes, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Recording body measurement for device {}", maskDeviceId(deviceId));

        return validateAndExecuteMutation("recordBodyMeasurement", () -> {
            var parsedBicepsLeft = parseOptionalPositiveBigDecimal(bicepsLeftCm, "bicepsLeftCm");
            var parsedBicepsRight = parseOptionalPositiveBigDecimal(bicepsRightCm, "bicepsRightCm");
            var parsedForearmLeft = parseOptionalPositiveBigDecimal(forearmLeftCm, "forearmLeftCm");
            var parsedForearmRight = parseOptionalPositiveBigDecimal(forearmRightCm, "forearmRightCm");
            var parsedChest = parseOptionalPositiveBigDecimal(chestCm, "chestCm");
            var parsedWaist = parseOptionalPositiveBigDecimal(waistCm, "waistCm");
            var parsedAbdomen = parseOptionalPositiveBigDecimal(abdomenCm, "abdomenCm");
            var parsedHips = parseOptionalPositiveBigDecimal(hipsCm, "hipsCm");
            var parsedNeck = parseOptionalPositiveBigDecimal(neckCm, "neckCm");
            var parsedShoulders = parseOptionalPositiveBigDecimal(shouldersCm, "shouldersCm");
            var parsedThighLeft = parseOptionalPositiveBigDecimal(thighLeftCm, "thighLeftCm");
            var parsedThighRight = parseOptionalPositiveBigDecimal(thighRightCm, "thighRightCm");
            var parsedCalfLeft = parseOptionalPositiveBigDecimal(calfLeftCm, "calfLeftCm");
            var parsedCalfRight = parseOptionalPositiveBigDecimal(calfRightCm, "calfRightCm");

            boolean hasAnyMeasurement = java.util.stream.Stream.of(
                    parsedBicepsLeft, parsedBicepsRight, parsedForearmLeft, parsedForearmRight,
                    parsedChest, parsedWaist, parsedAbdomen, parsedHips,
                    parsedNeck, parsedShoulders, parsedThighLeft, parsedThighRight,
                    parsedCalfLeft, parsedCalfRight
            ).anyMatch(java.util.Objects::nonNull);

            if (!hasAnyMeasurement) {
                throw new IllegalArgumentException("at least one measurement field must be provided");
            }

            var timestamp = measuredAt != null && !measuredAt.isBlank()
                    ? parseInstant(measuredAt, "measuredAt")
                    : Instant.now();

            var measurementId = "assistant-body-" + UUID.randomUUID();
            var payload = new BodyMeasurementPayload(
                    measurementId, timestamp,
                    parsedBicepsLeft, parsedBicepsRight,
                    parsedForearmLeft, parsedForearmRight,
                    parsedChest, parsedWaist, parsedAbdomen, parsedHips,
                    parsedNeck, parsedShoulders,
                    parsedThighLeft, parsedThighRight,
                    parsedCalfLeft, parsedCalfRight,
                    validateNotes(notes)
            );

            var idempotencyKey = deviceId + "|body-measurement|" + measurementId;
            var command = new StoreHealthEventsCommand(
                    List.of(new StoreHealthEventsCommand.EventEnvelope(
                            new IdempotencyKey(idempotencyKey),
                            "BodyMeasurementRecorded.v1",
                            timestamp,
                            payload
                    )),
                    new DeviceId(deviceId)
            );

            var result = healthEventsFacade.storeHealthEvents(command);
            validateStoreResult(result, "body measurement");

            var eventId = result.results().getFirst().eventId().value();
            log.info("Body measurement recorded: measurementId={}", sanitizeForLog(measurementId));
            return new MutationSuccess("Body measurement recorded successfully",
                    new BodyMeasurementRecordResult(eventId, measurementId, timestamp));
        });
    }

    @Tool(name = "deleteBodyMeasurement",
          description = "Deletes a body measurement. Use getBodyMeasurementsData first to get the eventId. " +
                        "IMPORTANT: Always confirm with the user before deleting. " +
                        "PARAMETER: eventId (String, required) - the eventId of the body measurement to delete.")
    public Object deleteBodyMeasurement(String eventId, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Deleting body measurement {} for device {}", sanitizeForLog(eventId), maskDeviceId(deviceId));

        return validateAndExecuteMutation("deleteBodyMeasurement", () -> {
            validateEventId(eventId);
            bodyMeasurementsFacade.deleteBodyMeasurement(deviceId, eventId);
            log.info("Body measurement deleted: eventId={}", sanitizeForLog(eventId));
            return new MutationSuccess("Body measurement deleted successfully", null);
        });
    }

    @Tool(name = "updateBodyMeasurement",
          description = "Updates an existing body measurement. Use getBodyMeasurementsData first to get the eventId. " +
                        "Only provided fields will be updated, others keep their existing values. " +
                        "PARAMETERS: eventId (String, required) - the eventId of the body measurement to update. " +
                        "measuredAt (String, optional) - ISO-8601 UTC timestamp. " +
                        "All body part params are optional Strings in cm (must provide at least one): " +
                        "bicepsLeftCm, bicepsRightCm, forearmLeftCm, forearmRightCm, chestCm, waistCm, abdomenCm, hipsCm, neckCm, shouldersCm, thighLeftCm, thighRightCm, calfLeftCm, calfRightCm. " +
                        "notes (String, optional) - additional notes.")
    public Object updateBodyMeasurement(String eventId, String measuredAt, String bicepsLeftCm, String bicepsRightCm,
            String forearmLeftCm, String forearmRightCm, String chestCm, String waistCm,
            String abdomenCm, String hipsCm, String neckCm, String shouldersCm,
            String thighLeftCm, String thighRightCm, String calfLeftCm, String calfRightCm,
            String notes, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        log.info("Updating body measurement {} for device {}", sanitizeForLog(eventId), maskDeviceId(deviceId));

        return validateAndExecuteMutation("updateBodyMeasurement", () -> {
            validateEventId(eventId);

            var parsedBicepsLeft = parseOptionalPositiveBigDecimal(bicepsLeftCm, "bicepsLeftCm");
            var parsedBicepsRight = parseOptionalPositiveBigDecimal(bicepsRightCm, "bicepsRightCm");
            var parsedForearmLeft = parseOptionalPositiveBigDecimal(forearmLeftCm, "forearmLeftCm");
            var parsedForearmRight = parseOptionalPositiveBigDecimal(forearmRightCm, "forearmRightCm");
            var parsedChest = parseOptionalPositiveBigDecimal(chestCm, "chestCm");
            var parsedWaist = parseOptionalPositiveBigDecimal(waistCm, "waistCm");
            var parsedAbdomen = parseOptionalPositiveBigDecimal(abdomenCm, "abdomenCm");
            var parsedHips = parseOptionalPositiveBigDecimal(hipsCm, "hipsCm");
            var parsedNeck = parseOptionalPositiveBigDecimal(neckCm, "neckCm");
            var parsedShoulders = parseOptionalPositiveBigDecimal(shouldersCm, "shouldersCm");
            var parsedThighLeft = parseOptionalPositiveBigDecimal(thighLeftCm, "thighLeftCm");
            var parsedThighRight = parseOptionalPositiveBigDecimal(thighRightCm, "thighRightCm");
            var parsedCalfLeft = parseOptionalPositiveBigDecimal(calfLeftCm, "calfLeftCm");
            var parsedCalfRight = parseOptionalPositiveBigDecimal(calfRightCm, "calfRightCm");

            var parsedMeasuredAt = measuredAt != null && !measuredAt.isBlank()
                    ? parseInstant(measuredAt, "measuredAt")
                    : null;

            boolean hasAnyUpdate = java.util.stream.Stream.of(
                    parsedBicepsLeft, parsedBicepsRight, parsedForearmLeft, parsedForearmRight,
                    parsedChest, parsedWaist, parsedAbdomen, parsedHips,
                    parsedNeck, parsedShoulders, parsedThighLeft, parsedThighRight,
                    parsedCalfLeft, parsedCalfRight
            ).anyMatch(java.util.Objects::nonNull)
                    || parsedMeasuredAt != null
                    || (notes != null && !notes.isBlank());

            if (!hasAnyUpdate) {
                throw new IllegalArgumentException("at least one measurement field must be provided");
            }

            var request = new UpdateBodyMeasurementRequest(
                    parsedBicepsLeft, parsedBicepsRight, parsedForearmLeft, parsedForearmRight,
                    parsedChest, parsedWaist, parsedAbdomen, parsedHips,
                    parsedNeck, parsedShoulders, parsedThighLeft, parsedThighRight,
                    parsedCalfLeft, parsedCalfRight, parsedMeasuredAt, validateNotes(notes)
            );

            bodyMeasurementsFacade.updateBodyMeasurement(deviceId, eventId, request);
            log.info("Body measurement updated: eventId={}", sanitizeForLog(eventId));
            return new MutationSuccess("Body measurement updated successfully", null);
        });
    }

    // ==================== HELPER METHODS ====================

    private <T> Object validateAndExecuteMutation(String toolName, MutationCommand<T> command) {
        var sample = aiMetrics.startTimer();
        try {
            var result = command.execute();
            aiMetrics.recordToolCall(toolName, sample, "success");
            return result;
        } catch (IllegalArgumentException e) {
            log.warn("Validation error in mutation {}: {}", toolName, e.getMessage());
            aiMetrics.recordToolCall(toolName, sample, "validation_error");
            return new ToolError(e.getMessage());
        } catch (Exception e) {
            log.error("Error executing mutation {}", toolName, e);
            aiMetrics.recordToolCall(toolName, sample, "error");
            return new ToolError(mapMutationErrorMessage(e));
        }
    }

    private <T> Object validateAndExecuteRangeQuery(String toolName, String startDateStr, String endDateStr, DateRangeQuery<T> query) {
        var sample = aiMetrics.startTimer();

        var startDateResult = parseDate(startDateStr);
        if (startDateResult instanceof ToolError error) {
            aiMetrics.recordToolCall(toolName, sample, "validation_error");
            return error;
        }

        var endDateResult = parseDate(endDateStr);
        if (endDateResult instanceof ToolError error) {
            aiMetrics.recordToolCall(toolName, sample, "validation_error");
            return error;
        }

        var start = (LocalDate) startDateResult;
        var end = (LocalDate) endDateResult;

        var validationError = validateDateRange(start, end);
        if (validationError != null) {
            aiMetrics.recordToolCall(toolName, sample, "validation_error");
            return validationError;
        }

        try {
            var result = query.execute(start, end);
            aiMetrics.recordToolCall(toolName, sample, "success");
            return result;
        } catch (Exception e) {
            log.error("Error executing range query from {} to {}", start, end, e);
            aiMetrics.recordToolCall(toolName, sample, "error");
            return new ToolError("Unable to retrieve data. Please try again later.");
        }
    }

    private <T> Object validateAndExecuteSingleDateQuery(String toolName, String dateStr, SingleDateQuery<T> query) {
        var sample = aiMetrics.startTimer();

        var dateResult = parseDate(dateStr);
        if (dateResult instanceof ToolError error) {
            aiMetrics.recordToolCall(toolName, sample, "validation_error");
            return error;
        }

        var date = (LocalDate) dateResult;

        var validationError = validateSingleDate(date);
        if (validationError != null) {
            aiMetrics.recordToolCall(toolName, sample, "validation_error");
            return validationError;
        }

        try {
            var result = query.execute(date);
            aiMetrics.recordToolCall(toolName, sample, "success");
            return result;
        } catch (Exception e) {
            log.error("Error executing single date query for {}", date, e);
            aiMetrics.recordToolCall(toolName, sample, "error");
            return new ToolError("Unable to retrieve data. Please try again later.");
        }
    }

    private Object parseDate(String dateStr) {
        if (dateStr == null || dateStr.isBlank()) {
            log.warn("Empty date provided to tool");
            return new ToolError("Date cannot be empty. Please provide a date in YYYY-MM-DD format.");
        }

        try {
            return LocalDate.parse(dateStr);
        } catch (DateTimeParseException e) {
            log.warn("Invalid date format: {}", dateStr);
            return new ToolError("Invalid date format: '" + dateStr + "'. Please use ISO-8601 format (YYYY-MM-DD), e.g. '2025-11-24'.");
        }
    }

    private ToolError validateDateRange(LocalDate start, LocalDate end) {
        var today = LocalDate.now();

        if (start.isAfter(end)) {
            log.warn("Start date {} is after end date {}", start, end);
            return new ToolError("Start date cannot be after end date. Please swap the dates.");
        }

        if (end.isAfter(today)) {
            log.warn("End date {} is in the future", end);
            return new ToolError("Cannot query future dates. The end date must be today (" + today + ") or earlier.");
        }

        var daysBetween = ChronoUnit.DAYS.between(start, end);
        if (daysBetween > MAX_DATE_RANGE_DAYS) {
            log.warn("Date range {} to {} exceeds {} days", start, end, MAX_DATE_RANGE_DAYS);
            return new ToolError("Date range cannot exceed " + MAX_DATE_RANGE_DAYS + " days. Please narrow down the date range.");
        }

        var maxHistoricalDate = today.minusYears(MAX_HISTORICAL_YEARS);
        if (start.isBefore(maxHistoricalDate)) {
            log.warn("Start date {} is more than {} years ago", start, MAX_HISTORICAL_YEARS);
            return new ToolError("Cannot query data older than " + MAX_HISTORICAL_YEARS + " years. Earliest allowed date is " + maxHistoricalDate + ".");
        }

        return null;
    }

    private ToolError validateSingleDate(LocalDate date) {
        var today = LocalDate.now();

        if (date.isAfter(today)) {
            log.warn("Date {} is in the future", date);
            return new ToolError("Cannot query future dates. The date must be today (" + today + ") or earlier.");
        }

        var maxHistoricalDate = today.minusYears(MAX_HISTORICAL_YEARS);
        if (date.isBefore(maxHistoricalDate)) {
            log.warn("Date {} is more than {} years ago", date, MAX_HISTORICAL_YEARS);
            return new ToolError("Cannot query data older than " + MAX_HISTORICAL_YEARS + " years. Earliest allowed date is " + maxHistoricalDate + ".");
        }

        return null;
    }

    // ==================== PARSING HELPERS ====================

    private <E extends Enum<E>> E parseEnum(Class<E> enumClass, String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " cannot be empty");
        }
        try {
            return Enum.valueOf(enumClass, value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid " + fieldName + ": '" + value + "'. Valid values: " +
                    String.join(", ", java.util.Arrays.stream(enumClass.getEnumConstants()).map(Enum::name).toList()), e);
        }
    }

    private int parseNonNegativeInt(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " cannot be empty");
        }
        String trimmed = value.trim();
        try {
            int parsed = Integer.parseInt(trimmed);
            if (parsed < 0) {
                throw new IllegalArgumentException(fieldName + " must be non-negative");
            }
            return parsed;
        } catch (NumberFormatException e) {
            try {
                double parsedDouble = Double.parseDouble(trimmed);
                if (parsedDouble < 0) {
                    throw new IllegalArgumentException(fieldName + " must be non-negative", e);
                }
                return (int) Math.round(parsedDouble);
            } catch (NumberFormatException ignored) {
                throw new IllegalArgumentException("Invalid " + fieldName + ": '" + value + "'. Must be a non-negative integer.", e);
            }
        }
    }

    private static String validateNotes(String notes) {
        if (notes != null && notes.length() > 500) {
            throw new IllegalArgumentException("notes must not exceed 500 characters");
        }
        return notes;
    }

    private BigDecimal parseOptionalPositiveBigDecimal(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            var parsed = new BigDecimal(value.trim());
            if (parsed.compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException(fieldName + " must be a positive number, got: " + value);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(fieldName + " must be a valid decimal number, got: " + value, e);
        }
    }

    private BigDecimal parsePositiveBigDecimal(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " cannot be empty");
        }
        try {
            var parsed = new BigDecimal(value.trim());
            if (parsed.compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException(fieldName + " must be positive");
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid " + fieldName + ": '" + value + "'. Must be a positive number.", e);
        }
    }

    private Instant parseInstant(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " cannot be empty");
        }
        try {
            return Instant.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid " + fieldName + ": '" + value + "'. Must be ISO-8601 UTC format, e.g. '2025-11-24T12:00:00Z'.", e);
        }
    }

    private static final int MAX_TITLE_LENGTH = 200;
    private static final int MAX_BODY_COMPOSITION_JSON_LENGTH = 2000;
    private static final int MAX_WORKOUT_BACKDATE_DAYS = 30;

    private void validateTitle(String title) {
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("title cannot be empty");
        }
        if (title.length() > MAX_TITLE_LENGTH) {
            throw new IllegalArgumentException("title cannot exceed " + MAX_TITLE_LENGTH + " characters");
        }
    }

    private void validateWorkoutTimestamp(Instant timestamp) {
        var now = Instant.now();
        if (timestamp.isAfter(now)) {
            throw new IllegalArgumentException("Workout date cannot be in the future");
        }
        long daysBetween = ChronoUnit.DAYS.between(timestamp, now);
        if (daysBetween > MAX_WORKOUT_BACKDATE_DAYS) {
            throw new IllegalArgumentException("Workout date cannot be more than " + MAX_WORKOUT_BACKDATE_DAYS + " days in the past");
        }
    }

    private void validateEventId(String eventId) {
        if (eventId == null || eventId.isBlank()) {
            throw new IllegalArgumentException("eventId cannot be empty");
        }
        if (eventId.length() > 64) {
            throw new IllegalArgumentException("eventId is too long");
        }
    }

    private void validateStoreResult(StoreHealthEventsResult result, String entityName) {
        if (result.results().isEmpty() ||
                result.results().getFirst().status() == StoreHealthEventsResult.EventStatus.invalid) {
            var errorDetail = result.results().isEmpty() ? "No result" :
                    result.results().getFirst().error() != null ?
                            result.results().getFirst().error().message() : "Unknown error";
            throw new IllegalStateException("Failed to store " + entityName + ": " + errorDetail);
        }
    }

    private String mapMutationErrorMessage(Exception e) {
        var message = e.getMessage();
        if (message == null) return "An unexpected error occurred. Please try again.";
        if (message.contains("not found") || message.contains("NotFoundException")) return "The requested item was not found.";
        if (message.contains("not a workout") || message.contains("not a meal")) return "The specified event is not the correct type.";
        return "An error occurred while processing your request. Please try again.";
    }

    private void saveToCatalogQuietly(String deviceId, String title, String mealType,
                                      int caloriesKcal, int proteinGrams, int fatGrams,
                                      int carbohydratesGrams, String healthRating) {
        try {
            mealCatalogFacade.saveProduct(deviceId,
                    new com.healthassistant.mealcatalog.api.dto.SaveProductRequest(
                            title, mealType, caloriesKcal, proteinGrams, fatGrams,
                            carbohydratesGrams, healthRating
                    ));
        } catch (Exception e) {
            log.warn("Failed to save meal to catalog: {}", e.getMessage());
        }
    }

    private static String sanitizeForLog(String input) {
        if (input == null) return "null";
        return input.replaceAll("[\\r\\n\\t]", "_").substring(0, Math.min(input.length(), 100));
    }

    private static String maskDeviceId(String deviceId) {
        if (deviceId == null || deviceId.length() <= 8) return "***";
        return deviceId.substring(0, 4) + "..." + deviceId.substring(deviceId.length() - 4);
    }

    private Object parseOptionalDate(String dateStr) {
        if (dateStr == null || dateStr.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(dateStr.trim());
        } catch (DateTimeParseException e) {
            log.warn("Invalid optional date format: {}", dateStr);
            return new ToolError("Invalid date format: '" + dateStr + "'. Please use ISO-8601 format (YYYY-MM-DD), e.g. '2025-01-24'.");
        }
    }

    private String mapExamReadErrorMessage(Exception e) {
        var message = e.getMessage();
        if (message == null) return "Unable to retrieve data. Please try again later.";
        if (message.contains("not found") || message.contains("NotFoundException")) return "The requested examination was not found.";
        if (message.contains("Invalid") || message.contains("invalid")) return "Invalid request parameters. Please check the provided values.";
        return "Unable to retrieve data. Please try again later.";
    }

    // ==================== FUNCTIONAL INTERFACES & RECORDS ====================

    @FunctionalInterface
    private interface DateRangeQuery<T> {
        T execute(LocalDate start, LocalDate end);
    }

    @FunctionalInterface
    private interface SingleDateQuery<T> {
        T execute(LocalDate date);
    }

    @FunctionalInterface
    private interface MutationCommand<T> {
        T execute();
    }

    private String getDeviceId(ToolContext toolContext) {
        if (toolContext != null && toolContext.getContext() != null) {
            var id = toolContext.getContext().get(TOOL_CONTEXT_DEVICE_ID);
            if (id instanceof String s && !s.isBlank()) {
                return s;
            }
        }
        // MCP fallback: Bearer token auth always maps to the configured API-key device ID
        return appProperties.getApiKey().getDeviceId();
    }

    // ==================== MEMORY TOOLS ====================

    @Tool(name = "saveUserMemory",
          description = "Saves an important personal fact about the user to long-term memory, persisted across all conversations. " +
                        "Use PROACTIVELY when user shares preferences, goals, constraints, injuries, or habits worth remembering. " +
                        "Calling this with an existing key overwrites the old value. " +
                        "key: short snake_case English string (e.g. 'dietary_preference', 'training_time', 'injury'). " +
                        "value: concise description of the fact.")
    public Object saveUserMemory(String key, String value, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        return validateAndExecuteMutation("saveUserMemory", () -> {
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("Memory key must not be blank.");
            }
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("Memory value must not be blank.");
            }
            userMemoryService.upsertMemory(deviceId, key.trim(), value.trim());
            log.info("Memory saved: key='{}' for device {}", sanitizeForLog(key), maskDeviceId(deviceId));
            return new MutationSuccess("Memory saved: " + key.trim(), Map.of("key", key.trim(), "value", value.trim()));
        });
    }

    @Tool(name = "deleteUserMemory",
          description = "Deletes a previously saved memory fact about the user. " +
                        "Use when a fact is outdated, incorrect, or the user asks to forget something. " +
                        "key: the exact key of the memory to delete.")
    public Object deleteUserMemory(String key, ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        return validateAndExecuteMutation("deleteUserMemory", () -> {
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("Memory key must not be blank.");
            }
            var deleted = userMemoryService.deleteMemory(deviceId, key.trim());
            if (!deleted) {
                throw new IllegalArgumentException("No memory found with key: " + key.trim());
            }
            log.info("Memory deleted: key='{}' for device {}", sanitizeForLog(key), maskDeviceId(deviceId));
            return new MutationSuccess("Memory deleted: " + key.trim(), null);
        });
    }

    @Tool(name = "getUserMemories",
          description = "Lists all personal facts currently remembered about the user across all conversations. " +
                        "Use when user asks 'what do you remember about me?' or to check existing memories before saving.")
    public Object getUserMemories(ToolContext toolContext) {
        var deviceId = getDeviceId(toolContext);
        return validateAndExecuteMutation("getUserMemories", () -> {
            var memories = userMemoryService.loadMemories(deviceId);
            var memoriesMap = memories.stream()
                    .collect(Collectors.toMap(
                            UserMemory::getMemoryKey,
                            UserMemory::getMemoryValue,
                            (a, b) -> a,
                            LinkedHashMap::new
                    ));
            return new MutationSuccess(
                    memories.isEmpty() ? "No memories saved yet." : "Found " + memories.size() + " saved memories.",
                    memoriesMap
            );
        });
    }

    record ToolError(String message) {}

    record MutationSuccess(String message, Object data) {}

    private BodyComposition parseBodyComposition(String bodyCompositionJson) {
        if (bodyCompositionJson == null || bodyCompositionJson.isBlank()) {
            return BodyComposition.EMPTY;
        }
        if (bodyCompositionJson.length() > MAX_BODY_COMPOSITION_JSON_LENGTH) {
            throw new IllegalArgumentException("bodyCompositionJson is too long");
        }
        try {
            var parsed = objectMapper.readerFor(BodyComposition.class)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .<BodyComposition>readValue(bodyCompositionJson);
            return parsed != null ? parsed : BodyComposition.EMPTY;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid bodyCompositionJson format. Please provide a JSON object with supported body composition fields.", e);
        }
    }

    record BodyComposition(Integer score, BigDecimal bmi, BigDecimal bodyFatPercent, BigDecimal musclePercent,
                           BigDecimal hydrationPercent, BigDecimal boneMassKg, Integer bmrKcal, Integer visceralFatLevel,
                           BigDecimal subcutaneousFatPercent, BigDecimal proteinPercent, Integer metabolicAge,
                           BigDecimal idealWeightKg, BigDecimal weightControlKg, BigDecimal fatMassKg,
                           BigDecimal leanBodyMassKg, BigDecimal muscleMassKg, BigDecimal proteinMassKg, String bodyType) {
        static final BodyComposition EMPTY = new BodyComposition(null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null);
    }

    record WeightRecordResult(String eventId, BigDecimal weightKg, Instant measuredAt) {}

    record WorkoutRecordResult(String eventId, String workoutId, Instant performedAt, int exerciseCount, int totalSets) {}

    record SleepRecordResult(String eventId, Instant sleepStart, Instant sleepEnd, int totalMinutes) {}

    record BodyMeasurementRecordResult(String eventId, String measurementId, Instant measuredAt) {}

    record ExerciseCatalogResult(List<com.healthassistant.workout.api.dto.ExerciseDefinition> exercises) {}

    record RoutineListResult(List<com.healthassistant.workout.api.dto.RoutineListResponse> routines) {}

    record RoutineCreateResult(String routineId) {}
}
