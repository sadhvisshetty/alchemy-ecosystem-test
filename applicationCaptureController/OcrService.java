package com.example.loanprocessing;

import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

@Service
public class OcrService {

    private final ApplicationService applicationService;
    private final DocumentService documentService;
    private final AuditService auditService;
    private final Logger log = Logger.getLogger(OcrService.class.getName());

    public OcrService(ApplicationService applicationService, DocumentService documentService, AuditService auditService) {
        this.applicationService = applicationService;
        this.documentService = documentService;
        this.auditService = auditService;
    }

    @SuppressWarnings("unchecked")
    public void asyncOcrWorker(Map<String, Object> ocrPayload) {
        try {
            Thread.sleep(1000);
            String path = (String) ocrPayload.get("path");
            String appId = (String) ocrPayload.get("application_id");
            String docId = (String) ocrPayload.get("doc_id");
            Map<String, Object> extracted = new HashMap<>();
            extracted.put("name", null);
            extracted.put("dob", null);
            extracted.put("pan", null);
            extracted.put("address", null);
            extracted.put("income", null);
            extracted.put("confidence", 0.85);
            Map<String, Object> ocrResult = new HashMap<>();
            ocrResult.put("doc_id", docId);
            ocrResult.put("extracted", extracted);
            processOcrResult(appId, ocrResult);
        } catch (Exception e) {
            log.severe(e.toString());
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> processOcrResult(String applicationId, Map<String, Object> ocrResult) {
        try (java.sql.Connection conn = applicationService.getDataSource().getConnection()) {
            String docId = (String) ocrResult.get("doc_id");
            Map<String, Object> extracted = (Map<String, Object>) ocrResult.getOrDefault("extracted", new HashMap<>());
            double confidence = 0.0;
            Object confObj = extracted.get("confidence");
            if (confObj instanceof Number) confidence = ((Number) confObj).doubleValue();
            String sel = "SELECT encrypted_fields FROM applications WHERE app_id = ?";
            try (java.sql.PreparedStatement ps = conn.prepareStatement(sel)) {
                ps.setString(1, applicationId);
                java.sql.ResultSet rs = ps.executeQuery();
                if (!rs.next()) {
                    Map<String, Object> r = new HashMap<>();
                    r.put("matched_fields", new java.util.ArrayList<>());
                    r.put("mismatches", new java.util.ArrayList<>());
                    r.put("ocr_confidence", confidence);
                    return r;
                }
                String encrypted = rs.getString(1);
                Map<String, Object> pii = applicationService.getEncryptionService().decryptPii(encrypted);
                java.util.List<String> matched = new java.util.ArrayList<>();
                java.util.List<Map<String, Object>> mismatches = new java.util.ArrayList<>();
                for (String field : new String[]{"name", "dob", "pan", "address", "income"}) {
                    Object extractedValue = extracted.get(field);
                    Object storedValue = null;
                    if ("name".equals(field) || "dob".equals(field) || "pan".equals(field) || "address".equals(field)) {
                        Map<String, Object> personal = (Map<String, Object>) pii.getOrDefault("personal_details", Collections.emptyMap());
                        Map<String, Object> employment = (Map<String, Object>) pii.getOrDefault("employment_details", Collections.emptyMap());
                        storedValue = personal.getOrDefault(field, employment.get(field));
                    } else if ("income".equals(field)) {
                        Map<String, Object> financial = (Map<String, Object>) pii.getOrDefault("financial_details", Collections.emptyMap());
                        storedValue = financial.get("monthly_income");
                    }
                    if (extractedValue == null) continue;
                    String ev = String.valueOf(extractedValue).trim().toLowerCase();
                    String sv = storedValue == null ? "" : String.valueOf(storedValue).trim().toLowerCase();
                    if (ev.equals(sv)) {
                        matched.add(field);
                    } else {
                        Map<String, Object> mm = new HashMap<>();
                        mm.put("field", field);
                        mm.put("extracted", extractedValue);
                        mm.put("stored", storedValue);
                        mismatches.add(mm);
                    }
                }
                String status = "OK";
                if (confidence < ConfigConstants.OCR_CONF_THRESHOLD) status = "LOW_CONFIDENCE";
                boolean hasCriticalMismatch = mismatches.stream().anyMatch(m -> {
                    Object f = m.get("field");
                    return "pan".equals(f) || "name".equals(f) || "dob".equals(f);
                });
                if (hasCriticalMismatch && !"OK".equals(status)) {
                    String newStatus = ConfigConstants.STATUSES.get("DOCUMENT_REVIEW");
                    String upd = "UPDATE applications SET status = ?, updated_at = ? WHERE app_id = ?";
                    try (java.sql.PreparedStatement ups = conn.prepareStatement(upd)) {
                        ups.setString(1, newStatus);
                        ups.setString(2, Utils.nowIso());
                        ups.setString(3, applicationId);
                        ups.executeUpdate();
                        conn.commit();
                    }
                    auditService.recordAuditEvent(applicationId, "system", "ocr_flagged", Collections.singletonMap("doc_id", docId));
                }
                String updDoc = "UPDATE documents SET status = ? WHERE doc_id = ?";
                try (java.sql.PreparedStatement ups = conn.prepareStatement(updDoc)) {
                    ups.setString(1, "OCR_PROCESSED");
                    ups.setString(2, docId);
                    ups.executeUpdate();
                    conn.commit();
                }
                Map<String, Object> r = new HashMap<>();
                r.put("matched_fields", matched);
                r.put("mismatches", mismatches);
                r.put("ocr_confidence", confidence);
                return r;
            }
        } catch (Exception e) {
            log.severe(e.toString());
            Map<String, Object> r = new HashMap<>();
            r.put("matched_fields", new ArrayList<>());
            r.put("mismatches", new ArrayList<>());
            r.put("ocr_confidence", 0);
            return r;
        }
    }
}