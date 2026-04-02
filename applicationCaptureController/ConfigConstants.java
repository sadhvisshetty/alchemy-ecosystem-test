package com.example.loanprocessing;

import java.util.*;

public final class ConfigConstants {
    public static final String DB_PATH = "jdbc:sqlite:application_capture.db";
    public static final String DOC_STORE = "doc_store";
    public static final String ENC_KEY_FILE = "enc.key";
    public static final double OCR_CONF_THRESHOLD = 0.80;
    public static final Map<String, Integer> RETRY_POLICY;
    public static final Map<String, String> STATUSES;
    public static final Map<String, Map<String, Object>> PRODUCT_CONFIG;

    static {
        Map<String, Integer> rp = new HashMap<>();
        rp.put("max_retries", 3);
        rp.put("base_delay", 2);
        RETRY_POLICY = Collections.unmodifiableMap(rp);

        Map<String, String> sts = new HashMap<>();
        sts.put("CREATED", "CREATED");
        sts.put("INCOMPLETE", "INCOMPLETE");
        sts.put("NOT_ELIGIBLE_PRESCREEN", "NOT_ELIGIBLE_PRESCREEN");
        sts.put("INCOMPLETE_DOCS", "INCOMPLETE_DOCS");
        sts.put("DOCUMENT_REVIEW", "DOCUMENT_REVIEW");
        sts.put("READY_FOR_STP_DECISION", "READY_FOR_STP_DECISION");
        sts.put("AWAITING_UNDERWRITING", "AWAITING_UNDERWRITING");
        sts.put("BUREAU_RETRY_PENDING", "BUREAU_RETRY_PENDING");
        STATUSES = Collections.unmodifiableMap(sts);

        Map<String, Map<String, Object>> pc = new HashMap<>();
        Map<String, Object> personal = new HashMap<>();
        personal.put("min_age", 21);
        personal.put("max_age", 60);
        personal.put("min_amount", 50000);
        personal.put("max_amount", 2000000);
        personal.put("min_tenure_months", 12);
        personal.put("max_tenure_months", 60);
        personal.put("max_foir", 0.5);
        personal.put("required_documents", Arrays.asList("PAN", "Aadhar", "SalarySlip", "BankStatement"));
        Map<String, Integer> expiry = new HashMap<>();
        expiry.put("PAN", 10);
        expiry.put("Aadhar", 100);
        expiry.put("SalarySlip", 0);
        expiry.put("BankStatement", 0);
        personal.put("document_expiry_years", expiry);
        personal.put("blacklisted_professions", Arrays.asList("GAMBLER", "ILLEGAL_TRADE"));
        personal.put("negative_pincodes", Arrays.asList("999999", "000000"));
        pc.put("personal_loan_standard", Collections.unmodifiableMap(personal));
        PRODUCT_CONFIG = Collections.unmodifiableMap(pc);
    }

    private ConfigConstants() {}
}