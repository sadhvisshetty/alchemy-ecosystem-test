package com.example.loanprocessing;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import javax.sql.DataSource;
import java.io.File;
import java.io.FileOutputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;
import java.util.Base64;

@Service
public class DocumentService {

    private final DataSource dataSource;
    private final AuditService auditService;
    private final OcrService ocrService;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Logger log = Logger.getLogger(DocumentService.class.getName());
    private final ExecutorService ocrThreadPool = Executors.newFixedThreadPool(4);

    public DocumentService(DataSource dataSource, AuditService auditService, OcrService ocrService) {
        this.dataSource = dataSource;
        this.auditService = auditService;
        this.ocrService = ocrService;
    }

    @PostConstruct
    public void ensureDocStore() {
        File ds = new File(ConfigConstants.DOC_STORE);
        if (!ds.exists()) ds.mkdirs();
    }

    public Map<String, Object> captureDocuments(String applicationId, List<Map<String, Object>> documents, String actorId) {
        List<Map<String, Object>> stored = new ArrayList<>();
        List<Map<String, Object>> errors = new ArrayList<>();
        try {
            File appDir = new File(ConfigConstants.DOC_STORE, applicationId);
            if (!appDir.exists()) appDir.mkdirs();
            for (Map<String, Object> doc : documents) {
                try (Connection conn = dataSource.getConnection()) {
                    String docId = (String) doc.getOrDefault("doc_id", UUID.randomUUID().toString());
                    String filename = (String) doc.getOrDefault("filename", docId + ".bin");
                    String docType = (String) doc.getOrDefault("type", "UNKNOWN");
                    String contentB64 = (String) doc.get("content_base64");
                    if (contentB64 == null) {
                        errors.add(error("NO_CONTENT", docType, "Document content missing"));
                        continue;
                    }
                    byte[] content = Base64.getDecoder().decode(contentB64);
                    File outFile = new File(appDir, docId + "_" + filename);
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        fos.write(content);
                    }
                    String ts = Utils.nowIso();
                    String sql = "INSERT INTO documents (doc_id, app_id, filename, doc_type, path, uploaded_at, actor_id, status, metadata) VALUES (?,?,?,?,?,?,?,?,?)";
                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                        ps.setString(1, docId);
                        ps.setString(2, applicationId);
                        ps.setString(3, filename);
                        ps.setString(4, docType);
                        ps.setString(5, outFile.getAbsolutePath());
                        ps.setString(6, ts);
                        ps.setString(7, actorId);
                        ps.setString(8, "UPLOADED");
                        Map<String, Object> meta = Collections.singletonMap("original_size", content.length);
                        ps.setString(9, mapper.writeValueAsString(meta));
                        ps.executeUpdate();
                        conn.commit();
                    }
                    auditService.recordAuditEvent(applicationId, actorId, "document_uploaded", Collections.singletonMap("doc_id", docId));
                    stored.add(successDoc(docId, docType));
                    Map<String, Object> ocrPayload = new HashMap<>();
                    ocrPayload.put("application_id", applicationId);
                    ocrPayload.put("doc_id", docId);
                    ocrPayload.put("path", outFile.getAbsolutePath());
                    ocrPayload.put("doc_type", docType);
                    // submit async OCR
                    ocrThreadPool.submit(() -> ocrService.asyncOcrWorker(ocrPayload));
                } catch (Exception e) {
                    log.severe(e.toString());
                    errors.add(error("DOC_STORE_ERROR", (String) doc.get("type"), e.toString()));
                }
            }
            Map<String, Object> resp = new HashMap<>();
            resp.put("stored_docs", stored);
            resp.put("errors", errors);
            return resp;
        } catch (Exception e) {
            log.severe(e.toString());
            Map<String, Object> resp = new HashMap<>();
            resp.put("stored_docs", stored);
            resp.put("errors", Collections.singletonList(error("CAPTURE_DOC_ERROR", null, e.toString())));
            return resp;
        }
    }

    private Map<String, Object> successDoc(String docId, String type) {
        Map<String, Object> m = new HashMap<>();
        m.put("doc_id", docId);
        m.put("type", type);
        m.put("status", "UPLOADED");
        return m;
    }

    private Map<String, Object> error(String code, String field, String message) {
        Map<String, Object> e = new HashMap<>();
        e.put("code", code);
        e.put("field", field);
        e.put("message", message);
        return e;
    }

    public Map<String, Object> notifyCustomer(String applicationId, List<String> channel, String templateCode) {
        List<String> results = new ArrayList<>();
        try (Connection conn = dataSource.getConnection()) {
            String sql = "SELECT encrypted_fields, payload FROM applications WHERE app_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, applicationId);
                ResultSet rs = ps.executeQuery();
                if (!rs.next()) {
                    Map<String, Object> r = new HashMap<>();
                    r.put("success", false);
                    r.put("message_ids", Collections.emptyList());
                    return r;
                }
                String encrypted = rs.getString(1);
                Map<String, Object> pii = encryptionService.decryptPii(encrypted);
                Map<String, Object> personal = (Map<String, Object>) pii.getOrDefault("personal_details", Collections.emptyMap());
                String mobile = (String) personal.get("mobile");
                String email = (String) personal.get("email");
                if (channel.contains("sms") && mobile != null) {
                    String msgId = "SMS-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
                    log.info(String.format("{\"type\":\"sms\",\"to\":\"%s\",\"template\":\"%s\",\"app_id\":\"%s\",\"msg_id\":\"%s\"}", Utils.mask(mobile), templateCode, applicationId, msgId));
                    results.add(msgId);
                }
                if (channel.contains("email") && email != null) {
                    String msgId = "EMAIL-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
                    log.info(String.format("{\"type\":\"email\",\"to\":\"%s\",\"template\":\"%s\",\"app_id\":\"%s\",\"msg_id\":\"%s\"}", Utils.mask(email), templateCode, applicationId, msgId));
                    results.add(msgId);
                }
                auditService.recordAuditEvent(applicationId, "system", "notify_customer", Collections.singletonMap("channels", channel));
                Map<String, Object> r = new HashMap<>();
                r.put("success", true);
                r.put("message_ids", results);
                return r;
            }
        } catch (Exception e) {
            log.severe(e.toString());
            Map<String, Object> r = new HashMap<>();
            r.put("success", false);
            r.put("message_ids", Collections.emptyList());
            return r;
        }
    }

    // Expose for tests and other services
    public DataSource getDataSource() {
        return dataSource;
    }
}