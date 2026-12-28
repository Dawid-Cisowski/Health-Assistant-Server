-- =============================================================================
-- V79: Medical exams raw data record — provenance, AI conclusions marking,
--      canonical unit conversions, and physiological plausibility bounds.
-- =============================================================================

-- 1. Provenance and conclusions_source columns on examinations
ALTER TABLE examinations
    ADD COLUMN source_file_sha256 VARCHAR(64),
    ADD COLUMN imported_at        TIMESTAMPTZ,
    ADD COLUMN imported_by        VARCHAR(100),
    ADD COLUMN conclusions_source VARCHAR(30);

-- Mark existing AI-generated conclusions/summaries BEFORE migrating source values
UPDATE examinations
SET conclusions_source = 'AI_GENERATED'
WHERE (conclusions IS NOT NULL OR summary IS NOT NULL)
  AND source IN ('AI_IMPORT', 'CDA_IMPORT', 'UI_AI_PARSE', 'LAB_XML');

-- Normalize existing source values to canonical provenance taxonomy
UPDATE examinations
SET source = CASE
    WHEN source = 'AI_IMPORT'   THEN 'UI_AI_PARSE'
    WHEN source = 'CDA_IMPORT'  THEN 'LAB_XML'
    WHEN source = 'MANUAL'      THEN 'MANUAL'
    WHEN source = 'MCP_IMPORT'  THEN 'MCP_IMPORT'
    WHEN source = 'DEVICE_SYNC' THEN 'DEVICE_SYNC'
    WHEN source = 'UI_AI_PARSE' THEN 'UI_AI_PARSE'
    WHEN source = 'LAB_XML'     THEN 'LAB_XML'
    ELSE 'UNKNOWN'
END;

-- Backfill imported_at from created_at for historical records
UPDATE examinations
SET imported_at = created_at
WHERE imported_at IS NULL;

CREATE INDEX idx_examinations_device_source    ON examinations(device_id, source);
CREATE INDEX idx_examinations_device_date_id   ON examinations(device_id, date DESC, id DESC);
CREATE INDEX idx_examinations_device_type_date ON examinations(device_id, exam_type_code, date);

-- 2. Physiological plausibility bounds on marker_definitions
ALTER TABLE marker_definitions
    ADD COLUMN plausible_min DECIMAL(12, 4),
    ADD COLUMN plausible_max DECIMAL(12, 4);

-- Morphology (hematology)
UPDATE marker_definitions SET plausible_min = 0.1,   plausible_max = 500.0,
    unit_conversions = '{"10^3/ul": 1.0, "10^3/µl": 1.0, "10^9/l": 1.0, "g/l": 1.0, "k/ul": 1.0, "tys./ul": 1.0, "tys/µl": 1.0, "tys./µl": 1.0, "/ul": 0.001, "/µl": 0.001}'
WHERE code = 'WBC';
UPDATE marker_definitions SET plausible_min = 0.5,   plausible_max = 12.0,
    unit_conversions = '{"10^6/ul": 1.0, "10^6/µl": 1.0, "10^12/l": 1.0, "t/l": 1.0, "m/ul": 1.0, "mln./ul": 1.0, "mln/µl": 1.0, "mln./µl": 1.0}'
WHERE code = 'RBC';
UPDATE marker_definitions SET plausible_min = 3.0,   plausible_max = 25.0,
    unit_conversions = '{"g/l": 0.1, "mmol/l": 1.6114}'
WHERE code = 'HGB';
UPDATE marker_definitions SET plausible_min = 10.0,  plausible_max = 75.0,
    unit_conversions = '{"l/l": 100.0}'
WHERE code = 'HCT';
UPDATE marker_definitions SET plausible_min = 40.0,  plausible_max = 160.0 WHERE code = 'MCV';
UPDATE marker_definitions SET plausible_min = 10.0,  plausible_max = 60.0  WHERE code = 'MCH';
UPDATE marker_definitions SET plausible_min = 20.0,  plausible_max = 45.0,
    unit_conversions = '{"g/l": 0.1, "mmol/l": 1.6114}'
WHERE code = 'MCHC';
UPDATE marker_definitions SET plausible_min = 5.0,   plausible_max = 2500.0,
    unit_conversions = '{"10^3/ul": 1.0, "10^3/µl": 1.0, "10^9/l": 1.0, "g/l": 1.0, "k/ul": 1.0, "tys./ul": 1.0, "tys/µl": 1.0, "tys./µl": 1.0}'
WHERE code = 'PLT';
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 100.0 WHERE code IN ('NEUT', 'LYMPH', 'MONO', 'EOS', 'BASO', 'IG_PERC', 'NRBC_PERC', 'PLCR');
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 100.0,
    unit_conversions = '{"10^3/ul": 1.0, "10^3/µl": 1.0, "10^9/l": 1.0, "g/l": 1.0, "k/ul": 1.0, "tys./ul": 1.0, "tys/µl": 1.0}'
WHERE code IN ('NEUT_ABS', 'LYMPH_ABS', 'MONO_ABS', 'EOS_ABS', 'BASO_ABS', 'IG_ABS', 'NRBC');
UPDATE marker_definitions SET plausible_min = 20.0,  plausible_max = 100.0 WHERE code = 'RDW_SD';
UPDATE marker_definitions SET plausible_min = 5.0,   plausible_max = 40.0  WHERE code = 'RDW_CV';
UPDATE marker_definitions SET plausible_min = 5.0,   plausible_max = 35.0  WHERE code = 'PDW';
UPDATE marker_definitions SET plausible_min = 4.0,   plausible_max = 25.0  WHERE code = 'MPV';
UPDATE marker_definitions SET plausible_min = 0.01,  plausible_max = 5.0   WHERE code = 'PCT';

-- Lipid panel (canonical: mg/dL, conversions from mmol/L)
UPDATE marker_definitions SET plausible_min = 40.0,  plausible_max = 1000.0,
    unit_conversions = '{"mmol/l": 38.67}'
WHERE code IN ('CHOL', 'NON_HDL');
UPDATE marker_definitions SET plausible_min = 10.0,  plausible_max = 800.0,
    unit_conversions = '{"mmol/l": 38.67}'
WHERE code = 'LDL';
UPDATE marker_definitions SET plausible_min = 5.0,   plausible_max = 250.0,
    unit_conversions = '{"mmol/l": 38.67}'
WHERE code = 'HDL';
UPDATE marker_definitions SET plausible_min = 15.0,  plausible_max = 5000.0,
    unit_conversions = '{"mmol/l": 88.57}'
WHERE code = 'TG';
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 500.0,
    unit_conversions = '{"nmol/l": 0.4167}'
WHERE code = 'LPA';
UPDATE marker_definitions SET plausible_min = 0.1,   plausible_max = 5.0,
    unit_conversions = '{"mg/dl": 0.01, "g/dl": 10.0}'
WHERE code IN ('APO_B', 'APO_A1');

-- Thyroid
UPDATE marker_definitions SET plausible_min = 0.001, plausible_max = 500.0,
    unit_conversions = '{"uiu/ml": 1.0, "µiu/ml": 1.0, "miu/l": 1.0, "mu/l": 1.0}'
WHERE code = 'TSH';
UPDATE marker_definitions SET plausible_min = 0.3,   plausible_max = 50.0,
    unit_conversions = '{"pmol/l": 0.6513, "ng/l": 1.0}'
WHERE code = 'FT3';
UPDATE marker_definitions SET plausible_min = 0.1,   plausible_max = 20.0,
    unit_conversions = '{"pmol/l": 0.07773, "ng/l": 0.1}'
WHERE code = 'FT4';
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 10000.0,
    unit_conversions = '{"u/ml": 1.0, "kiu/l": 1.0}'
WHERE code IN ('ANTI_TPO', 'ANTI_TG');

-- Glucose / Diabetes
UPDATE marker_definitions SET plausible_min = 20.0,  plausible_max = 1500.0,
    unit_conversions = '{"mmol/l": 18.02}'
WHERE code = 'GLU';
UPDATE marker_definitions SET plausible_min = 2.0,   plausible_max = 25.0  WHERE code = 'HBA1C';
UPDATE marker_definitions SET plausible_min = 5.0,   plausible_max = 250.0 WHERE code = 'HBA1C_IFCC';
UPDATE marker_definitions SET plausible_min = 0.1,   plausible_max = 1000.0,
    unit_conversions = '{"uiu/ml": 1.0, "µiu/ml": 1.0, "miu/l": 1.0, "mu/l": 1.0, "pmol/l": 0.144}'
WHERE code IN ('INSULIN', 'INSULIN_FASTING');

-- Liver & Pancreas
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 20000.0 WHERE code IN ('ALT', 'AST', 'GGT', 'ALP', 'AMYLASE', 'LIPASE');
UPDATE marker_definitions SET plausible_min = 0.5,   plausible_max = 1000.0,
    unit_conversions = '{"mg/dl": 17.1}'
WHERE code = 'BILIR';
UPDATE marker_definitions SET plausible_min = 10.0,  plausible_max = 80.0,
    unit_conversions = '{"g/dl": 10.0}'
WHERE code = 'ALBUMIN';

-- Kidney
UPDATE marker_definitions SET plausible_min = 10.0,  plausible_max = 3000.0,
    unit_conversions = '{"mg/dl": 88.4}'
WHERE code = 'CREAT';
UPDATE marker_definitions SET plausible_min = 2.0,   plausible_max = 500.0,
    unit_conversions = '{"mmol/l": 6.006}'
WHERE code = 'UREA';
UPDATE marker_definitions SET plausible_min = 30.0,  plausible_max = 1500.0,
    unit_conversions = '{"mg/dl": 59.48}'
WHERE code = 'UA';
UPDATE marker_definitions SET plausible_min = 1.0,   plausible_max = 250.0,
    unit_conversions = '{"ml/min/1.73m^2": 1.0, "ml/min/1,73m2": 1.0, "ml/min/1.73 m2": 1.0}'
WHERE code = 'EGFR';

-- Inflammation
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 1000.0,
    unit_conversions = '{"mg/dl": 10.0}'
WHERE code = 'CRP';
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 200.0 WHERE code = 'ESR';
UPDATE marker_definitions SET plausible_min = 1.0,   plausible_max = 20000.0,
    unit_conversions = '{"ug/l": 1.0, "µg/l": 1.0}'
WHERE code = 'FERR';

-- Vitamins & Minerals
UPDATE marker_definitions SET plausible_min = 1.0,   plausible_max = 300.0,
    unit_conversions = '{"nmol/l": 0.4006, "ug/l": 1.0, "µg/l": 1.0}'
WHERE code = 'VIT_D';
UPDATE marker_definitions SET plausible_min = 20.0,  plausible_max = 10000.0,
    unit_conversions = '{"pmol/l": 1.3554, "ng/l": 1.0}'
WHERE code = 'VIT_B12';
UPDATE marker_definitions SET plausible_min = 0.5,   plausible_max = 200.0,
    unit_conversions = '{"nmol/l": 0.4413, "ug/l": 1.0, "µg/l": 1.0}'
WHERE code = 'FOLIC_ACID';
UPDATE marker_definitions SET plausible_min = 5.0,   plausible_max = 1000.0,
    unit_conversions = '{"umol/l": 5.585, "µmol/l": 5.585}'
WHERE code IN ('FE', 'TIBC');

-- Coagulation
UPDATE marker_definitions SET plausible_min = 0.4,   plausible_max = 20.0  WHERE code = 'INR';
UPDATE marker_definitions SET plausible_min = 5.0,   plausible_max = 150.0 WHERE code = 'PT';
UPDATE marker_definitions SET plausible_min = 5.0,   plausible_max = 200.0 WHERE code = 'PT_PERCENT';
UPDATE marker_definitions SET plausible_min = 10.0,  plausible_max = 250.0 WHERE code = 'APTT';
UPDATE marker_definitions SET plausible_min = 0.2,   plausible_max = 15.0,
    unit_conversions = '{"mg/dl": 0.01}'
WHERE code = 'FIBRINOGEN';
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 100000.0,
    unit_conversions = '{"ug/l": 1.0, "µg/l": 1.0, "mg/l": 1000.0, "ug/ml": 1000.0, "µg/ml": 1000.0}'
WHERE code = 'D_DIMER';

-- Electrolytes & Trace Elements
UPDATE marker_definitions SET plausible_min = 0.5,   plausible_max = 6.0,
    unit_conversions = '{"mg/dl": 0.2495}'
WHERE code = 'CA';
UPDATE marker_definitions SET plausible_min = 0.1,   plausible_max = 5.0,
    unit_conversions = '{"mg/dl": 0.4114}'
WHERE code = 'MG';
UPDATE marker_definitions SET plausible_min = 90.0,  plausible_max = 200.0,
    unit_conversions = '{"meq/l": 1.0}'
WHERE code = 'NA';
UPDATE marker_definitions SET plausible_min = 1.5,   plausible_max = 12.0,
    unit_conversions = '{"meq/l": 1.0}'
WHERE code = 'K';
UPDATE marker_definitions SET plausible_min = 0.1,   plausible_max = 6.0,
    unit_conversions = '{"mg/dl": 0.3229}'
WHERE code = 'P';
UPDATE marker_definitions SET plausible_min = 50.0,  plausible_max = 160.0,
    unit_conversions = '{"meq/l": 1.0}'
WHERE code = 'CL';
UPDATE marker_definitions SET plausible_min = 1.0,   plausible_max = 100.0,
    unit_conversions = '{"ug/dl": 0.153, "µg/dl": 0.153}'
WHERE code = 'ZINC';
UPDATE marker_definitions SET plausible_min = 1.0,   plausible_max = 100.0,
    unit_conversions = '{"ug/dl": 0.1574, "µg/dl": 0.1574}'
WHERE code = 'COPPER';

-- Cardiac biomarkers
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 100000.0,
    unit_conversions = '{"ng/l": 1.0}'
WHERE code IN ('NT_PRO_BNP', 'BNP');
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 100000.0,
    unit_conversions = '{"pg/ml": 1.0}'
WHERE code IN ('TROPONIN_I', 'TROPONIN_T');
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 5000.0 WHERE code = 'CK_MB';
UPDATE marker_definitions SET plausible_min = 1.0,   plausible_max = 200.0  WHERE code = 'HOMOCYSTEINE';

-- Hormones
UPDATE marker_definitions SET plausible_min = 1.0,   plausible_max = 5000.0,
    unit_conversions = '{"nmol/l": 28.84, "ng/ml": 100.0}'
WHERE code = 'TESTOSTERONE';
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 5000.0,
    unit_conversions = '{"pmol/l": 0.2724}'
WHERE code = 'ESTRADIOL';
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 500.0,
    unit_conversions = '{"nmol/l": 0.3145}'
WHERE code = 'PROGESTERONE';
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 500.0,
    unit_conversions = '{"iu/l": 1.0, "u/l": 1.0}'
WHERE code IN ('FSH', 'LH');
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 2000.0,
    unit_conversions = '{"ug/l": 1.0, "µg/l": 1.0, "miu/l": 0.04717}'
WHERE code = 'PROLACTIN';
UPDATE marker_definitions SET plausible_min = 0.1,   plausible_max = 200.0,
    unit_conversions = '{"nmol/l": 0.03625}'
WHERE code = 'CORTISOL';
UPDATE marker_definitions SET plausible_min = 1.0,   plausible_max = 2000.0,
    unit_conversions = '{"umol/l": 36.85, "µmol/l": 36.85}'
WHERE code = 'DHEAS';
UPDATE marker_definitions SET plausible_min = 1.0,   plausible_max = 500.0  WHERE code = 'SHBG';

-- Urine, Stool, SIBO, Allergy, Serology, Immunology, ECG, Imaging
UPDATE marker_definitions SET plausible_min = 3.5,   plausible_max = 9.5    WHERE code = 'URINE_PH';
UPDATE marker_definitions SET plausible_min = 0.99,  plausible_max = 1.06   WHERE code = 'URINE_SG';
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 50000.0 WHERE code IN ('URINE_PROTEIN', 'URINE_GLUCOSE', 'URINE_KETONES', 'URINE_BILIRUBIN', 'URINE_UROBILINOGEN', 'URINE_RBC', 'URINE_WBC', 'URINE_WBC_SEDIMENT', 'URINE_BACTERIA', 'URINE_CASTS', 'URINE_EPITHELIAL', 'URINE_EPITHELIAL_ROUND');
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 50000.0,
    unit_conversions = '{"mg/kg": 1.0, "µg/g": 1.0}'
WHERE code = 'CALPROTECTIN';
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 500.0  WHERE code IN ('H2_START', 'H2_DELTA', 'CH4_MAX', 'H2_CH4_DELTA');
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 50000.0 WHERE code IN ('IGE_TOTAL', 'IGE_SPECIFIC', 'ASO', 'ANTY_TGT_IGA');
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 100.0,
    unit_conversions = '{"mg/dl": 0.01}'
WHERE code IN ('IGA', 'IGG', 'IGM');
UPDATE marker_definitions SET plausible_min = 20.0,  plausible_max = 300.0  WHERE code = 'ECG_AVG_HR';
UPDATE marker_definitions SET plausible_min = 1.0,   plausible_max = 86400.0 WHERE code = 'ECG_DURATION_SEC';
UPDATE marker_definitions SET plausible_min = 0.0,   plausible_max = 2.0    WHERE code IN ('GASTROSCOPY_OVERALL', 'COLONOSCOPY_OVERALL', 'USG_ABDOMINAL_OVERALL', 'HISTOPATH_OVERALL', 'USG_THYROID_OVERALL', 'ECHO_OVERALL', 'CHEST_XRAY_OVERALL');
