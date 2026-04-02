package com.example.loanprocessing;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;

@Service
public class BureauService {

    private final ApplicationService applicationService;
    private final AuditService auditService;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Logger log = Logger.getLogger(BureauService.class.getName());
    private final ExecutorService bureauThreadPool = Executors.newFixedThreadPool(2);

    public BureauService(ApplicationService applicationService, AuditService auditService) {
        this.applicationService = applicationService;
        this.auditService = auditService;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> simulateExternalBureauCall(Map<String, Object> applicationPayload) {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException ignored) {}
        int score = 650;
        int activeLoans = 2;
        int worstDpd = 0;
        Number totalEmi = (Number) ((Map<String, Object>) applicationPayload.getOrDefault("financial_details", Collections.emptyMap())).getOrDefault("existing_emis", 0);
        String referenceId = "BUREAU-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("score", score);
        attributes.put("active_loans", activeLoans);
        attributes.put("worst_dpd", worstDpd);
        attributes.put("total_emi_obligations", totalEmi);
        Map<String, Object> raw = new HashMap<>();
        raw.put("score", score);
        Map<String, Object> res = new HashMap<>();
        res.put("reference_id", referenceId);
        res.put("attributes", attributes);
        res.put("raw_report", raw);
        return res;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> triggerBureauCall(String applicationId, boolean allowSync, String actorId) {
        try (Connection conn = applicationService.getDataSource().getConnection()) {
            String sel = "SELECT app_id, payload FROM applications WHERE app_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sel)) {
                ps.setString(1, applicationId);
                java.sql.ResultSet rs = ps.executeQuery();
                if (!rs.next()) {
                    return err("APPLICATION_NOT_FOUND");
                }
                String payloadJson = rs.getString(2);
                Map<String, Object> payload = mapper.readValue(payloadJson, Map.class);
                String consentSel = "SELECT id FROM consent WHERE app_id = ? AND consent_type = ?";
                try (PreparedStatement ps2 = conn.prepareStatement(consentSel)) {
                    ps2.setString(1, applicationId);
                    ps2.setString(2, "BUREAU");
                    java.sql.ResultSet rs2 = ps2.executeQuery();
                    if (!rs2.next()) {
                        return err("CONSENT_MISSING");
                    }
                }

                final int[] attempts = {0};
                java.util.concurrent.Callable<Map<String, Object>> doCall = new java.util.concurrent.Callable<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> call() {
                        attempts[0] += 1;
                        try {
                            Map<String, Object> res = simulateExternalBureauCall(payload);
                            String ref = (String) res.get("reference_id");
                            Object attributes = res.get("attributes");
                            String rawReport = mapper.writeValueAsString(res.get("raw_report"));
                            String ins = "INSERT INTO bureau (id, app_id, reference_id, attributes, raw_report, status, attempts, next_retry_at) VALUES (?,?,?,?,?,?,?,?)";
                            try (PreparedStatement ps3 = conn.prepareStatement(ins)) {
                                ps3.setString(1, UUID.randomUUID().toString());
                                ps3.setString(2, applicationId);
                                ps3.setString(3, ref);
                                ps3.setString(4, mapper.writeValueAsString(attributes));
                                ps3.setString(5, rawReport);
                                ps3.setString(6, "SUCCESS");
                                ps3.setInt(7, attempts[0]);
                                ps3.setString(8, null);
                                ps3.executeUpdate();
                                conn.commit();
                            }
                            auditService.recordAuditEvent(applicationId, actorId, "bureau_call_success", Collections.singletonMap("reference_id", ref));
                            Map<String, Object> r = new HashMap<>();
                            r.put("success", true);
                            r.put("bureau_reference_id", res.get("reference_id"));
                            r.put("attributes", res.get("attributes"));
                            return r;
                        } catch (Exception e) {
                            log.severe(e.toString());
                            try {
                                Instant nextRetry = Instant.now().plus(ConfigConstants.RETRY_POLICY.get("base_delay") * (long)Math.pow(2, Math.max(0, attempts[0]-1)), ChronoUnit.SECONDS);
                                String ins = "INSERT INTO bureau (id, app_id, reference_id, attributes, raw_report, status, attempts, next_retry_at) VALUES (?,?,?,?,?,?,?,?)";
                                try (PreparedStatement ps4 = conn.prepareStatement(ins)) {
                                    ps4.setString(1, UUID.randomUUID().toString());
                                    ps4.setString(2, applicationId);
                                    ps4.setString(3, null);
                                    ps4.setString(4, null);
                                    ps4.setString(5, null);
                                    ps4.setString(6, "FAILED");
                                    ps4.setInt(7, attempts[0]);
                                    ps4.setString(8, nextRetry.toString());
                                    ps4.executeUpdate();
                                    conn.commit();
                                }
                                if (attempts[0] < ConfigConstants.RETRY_POLICY.get("max_retries")) {
                                    Thread.sleep(ConfigConstants.RETRY_POLICY.get("base_delay") * (long)Math.pow(2, (attempts[0]-1)) * 1000);
                                    return call();
                                }
                                auditService.recordAuditEvent(applicationId, actorId, "bureau_call_failed", Collections.singletonMap("attempts", attempts[0]));
                                String upd = "UPDATE applications SET status = ?, updated_at = ? WHERE app_id = ?";
                                try (PreparedStatement ups = conn.prepareStatement(upd)) {
                                    ups.setString(1, ConfigConstants.STATUSES.get("BUREAU_RETRY_PENDING"));
                                    ups.setString(2, Utils.nowIso());
                                    ups.setString(3, applicationId);
                                    ups.executeUpdate();
                                    conn.commit();
                                }
                                Map<String, Object> r = new HashMap<>();
                                r.put("success", false);
                                r.put("error", "BUREAU_FAILED");
                                r.put("attempts", attempts[0]);
                                return r;
                            } catch (Exception ex) {
                                log.severe(ex.toString());
                                Map<String, Object> er = new HashMap<>();
                                er.put("success", false);
                                er.put("error", ex.toString());
                                return er;
                            }
                        }
                    }
                };

                if (allowSync) {
                    return doCall.call();
                } else {
                    bureauThreadPool.submit(() -> {
                        try {
                            doCall.call();
                        } catch (Exception ex) {
                            log.severe(ex.toString());
                        }
                    });
                    Map<String, Object> r = new HashMap<>();
                    r.put("success", true);
                    r.put("bureau_reference_id", null);
                    r.put("attributes", null);
                    return r;
                }
            }
        } catch (Exception e) {
            log.severe(e.toString());
            Map<String, Object> r = new HashMap<>();
            r.put("success", false);
            r.put("error", e.toString());
            return r;
        }
    }

    private Map<String, Object> err(String code) {
        Map<String, Object> m = new HashMap<>();
        m.put("success", false);
        m.put("error", code);
        return m;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> routeToDecisioning(String applicationId, String actorId) {
        try (Connection conn = applicationService.getDataSource().getConnection()) {
            String sel = "SELECT product_code FROM applications WHERE app_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sel)) {
                ps.setString(1, applicationId);
                java.sql.ResultSet rs = ps.executeQuery();
                if (!rs.next()) {
                    return Collections.singletonMap("routed_to", null);
                }
                String productCode = rs.getString(1);
                if (productCode == null) productCode = "personal_loan_standard";
                String sel2 = "SELECT attributes FROM bureau WHERE app_id = ? AND status = ? LIMIT 1";
                Map<String, Object> attributes = null;
                try (PreparedStatement ps2 = conn.prepareStatement(sel2)) {
                    ps2.setString(1, applicationId);
                    ps2.setString(2, "SUCCESS");
                    java.sql.ResultSet rs2 = ps2.executeQuery();
                    if (rs2.next()) {
                        String attrJson = rs2.getString(1);
                        attributes = mapper.readValue(attrJson, Map.class);
                    }
                }
                Map<String, Object> config = ConfigConstants.PRODUCT_CONFIG.getOrDefault(productCode, Collections.emptyMap());
                boolean stp = false;
                if (attributes != null) {
                    int score = (Integer) attributes.getOrDefault("score", 0);
                    String selEnc = "SELECT encrypted_fields FROM applications WHERE app_id = ?";
                    try (PreparedStatement ps3 = conn.prepareStatement(selEnc)) {
                        ps3.setString(1, applicationId);
                        java.sql.ResultSet rs3 = ps3.executeQuery();
                        if (rs3.next()) {
                            String enc = rs3.getString(1);
                            Map<String, Object> pii = applicationService.getEncryptionService().decryptPii(enc);
                            Map<String, Object> financial = (Map<String, Object>) pii.getOrDefault("financial_details", Collections.emptyMap());
                            double monthlyIncome = ((Number) financial.getOrDefault("monthly_income", 0)).doubleValue();
                            double existing = ((Number) financial.getOrDefault("existing_emis", 0)).doubleValue();

                            String payloadSql = "SELECT payload FROM applications WHERE app_id = ?";
                            Map<String, Object> payload;
                            try (PreparedStatement ps4 = conn.prepareStatement(payloadSql)) {
                                ps4.setString(1, applicationId);
                                java.sql.ResultSet rs4 = ps4.executeQuery();
                                rs4.next();
                                String payloadJson = rs4.getString(1);
                                payload = mapper.readValue(payloadJson, Map.class);
                            }
                            Map<String, Object> loan = (Map<String, Object>) payload.getOrDefault("loan_details", Collections.emptyMap());
                            Number amountN = (Number) loan.getOrDefault("required_amount", 0);
                            Number tenureN = (Number) loan.getOrDefault("tenure_months", 0);
                            double requestedEmi = 0;
                            if (amountN.doubleValue() > 0 && tenureN.intValue() > 0) {
                                requestedEmi = amountN.doubleValue() / tenureN.doubleValue();
                            }
                            double foir = 0;
                            if (monthlyIncome > 0) {
                                foir = (existing + requestedEmi) / monthlyIncome;
                            }
                            double maxFoir = (Double) config.getOrDefault("max_foir", 1.0);
                            if (foir <= maxFoir && score >= 600) stp = true;
                        }
                    }
                }
                if (stp) {
                    String upd = "UPDATE applications SET status = ?, updated_at = ? WHERE app_id = ?";
                    try (PreparedStatement ups = conn.prepareStatement(upd)) {
                        ups.setString(1, ConfigConstants.STATUSES.get("READY_FOR_STP_DECISION"));
                        ups.setString(2, Utils.nowIso());
                        ups.setString(3, applicationId);
                        ups.executeUpdate();
                        conn.commit();
                    }
                    auditService.recordAuditEvent(applicationId, actorId, "routed_stp", Collections.emptyMap());
                    Map<String, Object> r = new HashMap<>();
                    r.put("routed_to", "STP_DECISION_ENGINE");
                    r.put("queue_key", null);
                    r.put("sla_deadline", null);
                    return r;
                } else {
                    String queueKey = productCode + ":" + applicationId.substring(0, Math.min(8, applicationId.length()));
                    String slaDeadline = Instant.now().plus(24, ChronoUnit.HOURS).toString();
                    String upd = "UPDATE applications SET status = ?, updated_at = ? WHERE app_id = ?";
                    try (PreparedStatement ups = conn.prepareStatement(upd)) {
                        ups.setString(1, ConfigConstants.STATUSES.get("AWAITING_UNDERWRITING"));
                        ups.setString(2, Utils.nowIso());
                        ups.setString(3, applicationId);
                        ups.executeUpdate();
                        conn.commit();
                    }
                    auditService.recordAuditEvent(applicationId, actorId, "routed_underwriting", Collections.singletonMap("queue_key", queueKey));
                    Map<String, Object> r = new HashMap<>();
                    r.put("routed_to", "UNDERWRITING_QUEUE");
                    r.put("queue_key", queueKey);
                    r.put("sla_deadline", slaDeadline);
                    return r;
                }
            }
        } catch (Exception e) {
            log.severe(e.toString());
            return Collections.singletonMap("routed_to", null);
        }
    }

    public Map<String, Object> requeueBureauCall(String applicationId, String actorId) {
        try (Connection conn = applicationService.getDataSource().getConnection()) {
            String sel = "SELECT id, attempts FROM bureau WHERE app_id = ? AND status = ? ORDER BY attempts DESC LIMIT 1";
            try (PreparedStatement ps = conn.prepareStatement(sel)) {
                ps.setString(1, applicationId);
                ps.setString(2, "FAILED");
                java.sql.ResultSet rs = ps.executeQuery();
                if (!rs.next()) {
                    Map<String, Object> r = new HashMap<>();
                    r.put("queued", false);
                    r.put("next_retry_at", null);
                    return r;
                }
                String recId = rs.getString(1);
                int attempts = rs.getInt(2);
                Instant nextRetry = Instant.now().plus(ConfigConstants.RETRY_POLICY.get("base_delay") * (long)Math.pow(2, attempts), ChronoUnit.SECONDS);
                String upd = "UPDATE bureau SET next_retry_at = ?, attempts = ? WHERE id = ?";
                try (PreparedStatement ups = conn.prepareStatement(upd)) {
                    ups.setString(1, nextRetry.toString());
                    ups.setInt(2, attempts + 1);
                    ups.setString(3, recId);
                    ups.executeUpdate();
                    conn.commit();
                }
                auditService.recordAuditEvent(applicationId, actorId, "bureau_requeue", Collections.singletonMap("next_retry_at", nextRetry.toString()));
                Map<String, Object> r = new HashMap<>();
                r.put("queued", true);
                r.put("next_retry_at", nextRetry.toString());
                return r;
            }
        } catch (Exception e) {
            log.severe(e.toString());
            Map<String, Object> r = new HashMap<>();
            r.put("queued", false);
            r.put("next_retry_at", null);
            return r;
        }
    }
}