package com.example.loanprocessing;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import javax.sql.DataSource;
import java.sql.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Logger;

@Service
public class ApplicationService {

    private final DataSource dataSource;
    private final EncryptionService encryptionService;
    private final AuditService auditService;
    private final DocumentService documentService;
    private final BureauService bureauService;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Logger log = Logger.getLogger(ApplicationService.class.getName());
    private final ReentrantLock persistLock = new ReentrantLock();

    public ApplicationService(DataSource dataSource, EncryptionService encryptionService, AuditService auditService, DocumentService documentService, BureauService bureauService) {
        this.dataSource = dataSource;
        this.encryptionService = encryptionService;
        this.auditService = auditService;
        this.documentService = documentService;
        this.bureauService = bureauService;
    }

    @PostConstruct
    public void ensureDirs() {
        // No-op here; DbInitializer creates directories.
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> validateFormats(Map<String, Object> payload) {
        List<Map<String, Object>> errors = new ArrayList<>();
        try {
            Map<String, Object> personal = (Map<String, Object>) payload.getOrDefault("personal_details", Collections.emptyMap());
            String pan = (String) personal.get("pan");
            String mobile = (String) personal.get("mobile");
            String email = (String) personal.get("email");
            if (pan != null && !Utils.PAN_REGEX.matcher(pan).matches()) {
                errors.add(error("INVALID_PAN", "personal_details.pan", "PAN format invalid"));
            }
            if (mobile != null && !Utils.MOBILE_REGEX.matcher(mobile).matches()) {
                errors.add(error("INVALID_MOBILE", "personal_details.mobile", "Mobile number invalid"));
            }
            if (email != null && !Utils.EMAIL_REGEX.matcher(email).matches()) {
                errors.add(error("INVALID_EMAIL", "personal_details.email", "Email format invalid"));
            }
            Map<String, Object> status = new HashMap<>();
            status.put("valid", errors.isEmpty());
            status.put("errors", errors);
            return status;
        } catch (Exception e) {
            log.severe(e.toString());
            Map<String, Object> status = new HashMap<>();
            status.put("valid", false);
            status.put("errors", Collections.singletonList(error("FORMAT_VALIDATION_ERROR", null, e.toString())));
            return status;
        }
    }

    private Map<String, Object> error(String code, String field, String message) {
        Map<String, Object> e = new HashMap<>();
        e.put("code", code);
        e.put("field", field);
        e.put("message", message);
        return e;
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> enforceConfigRules(Map<String, Object> payload, String productCode) {
        List<Map<String, Object>> errors = new ArrayList<>();
        try {
            Map<String, Object> config = ConfigConstants.PRODUCT_CONFIG.get(productCode);
            if (config == null) {
                return Collections.singletonList(error("INVALID_PRODUCT", "product_code", "Product configuration missing"));
            }
            Map<String, Object> personal = (Map<String, Object>) payload.getOrDefault("personal_details", Collections.emptyMap());
            Map<String, Object> employment = (Map<String, Object>) payload.getOrDefault("employment_details", Collections.emptyMap());
            Map<String, Object> financial = (Map<String, Object>) payload.getOrDefault("financial_details", Collections.emptyMap());
            Map<String, Object> loan = (Map<String, Object>) payload.getOrDefault("loan_details", Collections.emptyMap());

            String dob = (String) personal.get("dob");
            if (dob != null) {
                LocalDate dobDate = LocalDate.parse(dob, DateTimeFormatter.ISO_LOCAL_DATE);
                int age = (int) (java.time.temporal.ChronoUnit.YEARS.between(dobDate, LocalDate.now()));
                int minAge = (Integer) config.get("min_age");
                int maxAge = (Integer) config.get("max_age");
                if (age < minAge || age > maxAge) {
                    errors.add(error("AGE_LIMIT", "personal_details.dob", "Age " + age + " outside allowed range"));
                }
            } else {
                errors.add(error("MISSING_DOB", "personal_details.dob", "Date of birth required"));
            }

            Number amountN = (Number) loan.get("required_amount");
            Number tenureN = (Number) loan.get("tenure_months");
            if (amountN == null || tenureN == null) {
                errors.add(error("MISSING_LOAN_FIELDS", "loan_details", "Loan amount and tenure required"));
            } else {
                double amount = amountN.doubleValue();
                int tenure = tenureN.intValue();
                int minAmt = (Integer) config.get("min_amount");
                int maxAmt = (Integer) config.get("max_amount");
                if (amount < minAmt || amount > maxAmt) {
                    errors.add(error("AMOUNT_OUT_OF_RANGE", "loan_details.required_amount", "Requested amount outside range"));
                }
                int minTen = (Integer) config.get("min_tenure_months");
                int maxTen = (Integer) config.get("max_tenure_months");
                if (tenure < minTen || tenure > maxTen) {
                    errors.add(error("TENURE_OUT_OF_RANGE", "loan_details.tenure_months", "Requested tenure outside range"));
                }
            }

            Number monthlyIncomeN = (Number) financial.get("monthly_income");
            Number existingObligationsN = (Number) financial.getOrDefault("existing_emis", 0);
            double requestedEmi = 0;
            try {
                if (amountN != null && tenureN != null && tenureN.intValue() > 0) {
                    requestedEmi = amountN.doubleValue() / tenureN.doubleValue();
                }
            } catch (Exception ignored) {
                requestedEmi = 0;
            }
            double foir = 0;
            if (monthlyIncomeN != null && monthlyIncomeN.doubleValue() > 0) {
                foir = (existingObligationsN.doubleValue() + requestedEmi) / monthlyIncomeN.doubleValue();
                double maxFoir = (Double) config.get("max_foir");
                if (foir > maxFoir) {
                    errors.add(error("FOIR_EXCEEDED", "financial_details", String.format("FOIR %.2f exceeds allowed %s", foir, maxFoir)));
                }
            } else {
                errors.add(error("MISSING_INCOME", "financial_details.monthly_income", "Monthly income required"));
            }

            String profession = (String) employment.get("profession");
            Object bpObj = config.get("blacklisted_professions");
            if (profession != null && bpObj instanceof List) {
                List<String> bps = (List<String>) bpObj;
                if (bps.contains(profession.toUpperCase())) {
                    errors.add(error("BLACKLISTED_PROFESSION", "employment_details.profession", "Profession not eligible"));
                }
            }

            String pincode = (String) personal.get("pincode");
            Object negPinsObj = config.get("negative_pincodes");
            if (pincode != null && negPinsObj instanceof List) {
                List<String> np = (List<String>) negPinsObj;
                if (np.contains(pincode)) {
                    errors.add(error("NEGATIVE_PINCODE", "personal_details.pincode", "Area not eligible"));
                }
            }

            String employer = (String) employment.get("employer_name");
            Object allowedEmployers = employment.get("allowed_employers");
            if (allowedEmployers instanceof List && employer != null) {
                List<?> list = (List<?>) allowedEmployers;
                if (!list.contains(employer)) {
                    errors.add(error("EMPLOYER_NOT_ELIGIBLE", "employment_details.employer_name", "Employer not eligible"));
                }
            }
            return errors;
        } catch (Exception e) {
            log.severe(e.toString());
            return Collections.singletonList(error("CONFIG_RULE_ERROR", null, e.toString()));
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> validateFields(Map<String, Object> payload) {
        List<Map<String, Object>> errors = new ArrayList<>();
        try {
            List<String> requiredPersonal = Arrays.asList("name", "dob", "pan", "mobile", "email");
            Map<String, Object> personal = (Map<String, Object>) payload.getOrDefault("personal_details", Collections.emptyMap());
            for (String f : requiredPersonal) {
                if (personal.get(f) == null) {
                    errors.add(error("MISSING_FIELD", "personal_details." + f, "Field required"));
                }
            }
            Map<String, Object> loan = (Map<String, Object>) payload.getOrDefault("loan_details", Collections.emptyMap());
            if (loan.get("required_amount") == null || loan.get("tenure_months") == null) {
                errors.add(error("MISSING_FIELD", "loan_details", "Loan amount and tenure required"));
            }
            String productCode = (String) payload.getOrDefault("product_code", "personal_loan_standard");
            List<Map<String, Object>> configErrors = enforceConfigRules(payload, productCode);
            errors.addAll(configErrors);
            Map<String, Object> result = new HashMap<>();
            result.put("valid", errors.isEmpty());
            result.put("errors", errors);
            return result;
        } catch (Exception e) {
            log.severe(e.toString());
            Map<String, Object> res = new HashMap<>();
            res.put("valid", false);
            res.put("errors", Collections.singletonList(error("FIELD_VALIDATION_ERROR", null, e.toString())));
            return res;
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> persistApplication(Map<String, Object> applicationObj) {
        Map<String, Object> resp = new HashMap<>();
        persistLock.lock();
        try (Connection conn = dataSource.getConnection()) {
            String appUuid = UUID.randomUUID().toString();
            String appId = (String) applicationObj.getOrDefault("application_id", Utils.generateApplicationId());
            Map<String, Object> payload = (Map<String, Object>) applicationObj.getOrDefault("payload", Collections.emptyMap());
            String productCode = (String) applicationObj.getOrDefault("product_code", "personal_loan_standard");
            String actorId = (String) applicationObj.getOrDefault("actor_id", "system");
            String idempotencyKey = (String) applicationObj.get("idempotency_key");

            Map<String, Object> piiFields = new HashMap<>();
            piiFields.put("personal_details", payload.getOrDefault("personal_details", Collections.emptyMap()));
            piiFields.put("employment_details", payload.getOrDefault("employment_details", Collections.emptyMap()));
            piiFields.put("financial_details", payload.getOrDefault("financial_details", Collections.emptyMap()));

            String encrypted = encryptionService.encryptPii(piiFields);

            String selectSql = "SELECT id FROM applications WHERE idempotency_key = ?";
            try (PreparedStatement ps = conn.prepareStatement(selectSql)) {
                ps.setString(1, idempotencyKey);
                ResultSet rs = ps.executeQuery();
                String ts = Utils.nowIso();
                if (rs.next()) {
                    String updateSql = "UPDATE applications SET payload = ?, status = ?, updated_at = ?, actor_id = ?, encrypted_fields = ? WHERE idempotency_key = ?";
                    try (PreparedStatement ups = conn.prepareStatement(updateSql)) {
                        ups.setString(1, mapper.writeValueAsString(payload));
                        ups.setString(2, (String) applicationObj.get("status"));
                        ups.setString(3, ts);
                        ups.setString(4, actorId);
                        ups.setString(5, encrypted);
                        ups.setString(6, idempotencyKey);
                        ups.executeUpdate();
                    }
                    conn.commit();
                    auditService.recordAuditEvent(appId, actorId, "application_updated", Collections.singletonMap("status", applicationObj.get("status")));
                    resp.put("success", true);
                    resp.put("persisted_id", appId);
                    return resp;
                }
            }

            String insertSql = "INSERT INTO applications (id, app_id, payload, status, created_at, updated_at, idempotency_key, actor_id, product_code, encrypted_fields) VALUES (?,?,?,?,?,?,?,?,?,?)";
            try (PreparedStatement ins = conn.prepareStatement(insertSql)) {
                String ts = Utils.nowIso();
                ins.setString(1, appUuid);
                ins.setString(2, appId);
                ins.setString(3, mapper.writeValueAsString(payload));
                ins.setString(4, (String) applicationObj.get("status"));
                ins.setString(5, ts);
                ins.setString(6, ts);
                ins.setString(7, idempotencyKey);
                ins.setString(8, actorId);
                ins.setString(9, productCode);
                ins.setString(10, encrypted);
                ins.executeUpdate();
            }
            conn.commit();
            auditService.recordAuditEvent(appId, actorId, "application_created", Collections.singletonMap("status", applicationObj.get("status")));
            resp.put("success", true);
            resp.put("persisted_id", appId);
            return resp;
        } catch (Exception e) {
            log.severe(e.toString());
            resp.put("success", false);
            resp.put("error", e.toString());
            return resp;
        } finally {
            persistLock.unlock();
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> createApplication(Map<String, Object> payload) {
        try {
            String correlationId = (String) payload.getOrDefault("correlation_id", UUID.randomUUID().toString());
            String actorId = (String) payload.getOrDefault("actor_id", "anonymous");
            String idempotencyKey = (String) payload.get("idempotency_key");

            Map<String, Object> validateFmt = validateFormats(payload);
            if (!Boolean.TRUE.equals(validateFmt.get("valid"))) {
                String status = ConfigConstants.STATUSES.get("INCOMPLETE");
                return createAppResponse(null, status, (List<?>) validateFmt.get("errors"));
            }
            Map<String, Object> validateFieldRes = validateFields(payload);
            if (!Boolean.TRUE.equals(validateFieldRes.get("valid"))) {
                String status = ConfigConstants.STATUSES.get("NOT_ELIGIBLE_PRESCREEN");
                return createAppResponse(null, status, (List<?>) validateFieldRes.get("errors"));
            }
            String appId = Utils.generateApplicationId();
            Map<String, Object> appObj = new HashMap<>();
            appObj.put("application_id", appId);
            appObj.put("payload", payload);
            appObj.put("status", ConfigConstants.STATUSES.get("CREATED"));
            appObj.put("idempotency_key", idempotencyKey);
            appObj.put("actor_id", actorId);
            appObj.put("product_code", payload.getOrDefault("product_code", "personal_loan_standard"));

            Map<String, Object> res = persistApplication(appObj);
            if (!Boolean.TRUE.equals(res.get("success"))) {
                return createAppResponse(null, ConfigConstants.STATUSES.get("INCOMPLETE"), Collections.singletonList(error("PERSIST_ERROR", null, (String) res.get("error"))));
            }
            // notify customer - non-blocking style but keep return parity
            documentService.notifyCustomer(appId, Arrays.asList("sms", "email"), "APP_CREATED");
            return createAppResponse(appId, ConfigConstants.STATUSES.get("CREATED"), Collections.emptyList());
        } catch (Exception e) {
            log.severe(e.toString());
            return createAppResponse(null, ConfigConstants.STATUSES.get("INCOMPLETE"), Collections.singletonList(error("CREATE_EXCEPTION", null, e.toString())));
        }
    }

    private Map<String, Object> createAppResponse(String applicationId, String status, List<?> errors) {
        Map<String, Object> r = new HashMap<>();
        r.put("application_id", applicationId);
        r.put("status", status);
        r.put("errors", errors);
        return r;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> getApplicationStatus(String applicationId) {
        try (Connection conn = dataSource.getConnection()) {
            String sel = "SELECT status, updated_at FROM applications WHERE app_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sel)) {
                ps.setString(1, applicationId);
                ResultSet rs = ps.executeQuery();
                if (!rs.next()) {
                    Map<String, Object> r = new HashMap<>();
                    r.put("application_id", applicationId);
                    r.put("status", null);
                    r.put("last_updated", null);
                    r.put("audit_trail_summary", Collections.emptyList());
                    return r;
                }
                String status = rs.getString(1);
                String updated = rs.getString(2);
                String auditsSql = "SELECT audit_id, actor_id, action, timestamp FROM audits WHERE app_id = ? ORDER BY timestamp DESC LIMIT 10";
                List<Map<String, Object>> audits = new ArrayList<>();
                try (PreparedStatement ps2 = conn.prepareStatement(auditsSql)) {
                    ps2.setString(1, applicationId);
                    ResultSet rs2 = ps2.executeQuery();
                    while (rs2.next()) {
                        Map<String, Object> a = new HashMap<>();
                        a.put("audit_id", rs2.getString(1));
                        a.put("actor_id", rs2.getString(2));
                        a.put("action", rs2.getString(3));
                        a.put("timestamp", rs2.getString(4));
                        audits.add(a);
                    }
                }
                Map<String, Object> r = new HashMap<>();
                r.put("application_id", applicationId);
                r.put("status", status);
                r.put("last_updated", updated);
                r.put("audit_trail_summary", audits);
                return r;
            }
        } catch (Exception e) {
            log.severe(e.toString());
            Map<String, Object> r = new HashMap<>();
            r.put("application_id", applicationId);
            r.put("status", null);
            r.put("last_updated", null);
            r.put("audit_trail_summary", Collections.emptyList());
            return r;
        }
    }

    // Expose helper used elsewhere
    public DataSource getDataSource() {
        return dataSource;
    }

    public EncryptionService getEncryptionService() {
        return encryptionService;
    }

    public AuditService getAuditService() {
        return auditService;
    }

}