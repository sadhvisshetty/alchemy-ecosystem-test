package com.example.loanprocessing;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.*;
import java.util.logging.Logger;

@Service
public class ConsentService {

    private final DataSource dataSource;
    private final AuditService auditService;
    private final Logger log = Logger.getLogger(ConsentService.class.getName());
    private final ObjectMapper mapper = new ObjectMapper();

    public ConsentService(DataSource dataSource, AuditService auditService) {
        this.dataSource = dataSource;
        this.auditService = auditService;
    }

    public boolean validateConsentBeforeCall(String applicationId, String consentType) {
        try (Connection conn = dataSource.getConnection()) {
            String sel = "SELECT id FROM consent WHERE app_id = ? AND consent_type = ?";
            try (PreparedStatement ps = conn.prepareStatement(sel)) {
                ps.setString(1, applicationId);
                ps.setString(2, consentType);
                java.sql.ResultSet rs = ps.executeQuery();
                return rs.next();
            }
        } catch (Exception e) {
            log.severe(e.toString());
            return false;
        }
    }

    public Map<String, Object> addConsent(String applicationId, String consentType, String actorId, Map<String, Object> details) {
        try (Connection conn = dataSource.getConnection()) {
            String cid = UUID.randomUUID().toString();
            String ts = Utils.nowIso();
            String ins = "INSERT INTO consent (id, app_id, consent_type, granted_at, actor_id, details) VALUES (?,?,?,?,?,?)";
            try (PreparedStatement ps = conn.prepareStatement(ins)) {
                ps.setString(1, cid);
                ps.setString(2, applicationId);
                ps.setString(3, consentType);
                ps.setString(4, ts);
                ps.setString(5, actorId);
                ps.setString(6, mapper.writeValueAsString(details == null ? Collections.emptyMap() : details));
                ps.executeUpdate();
                conn.commit();
            }
            auditService.recordAuditEvent(applicationId, actorId, "consent_granted", Collections.singletonMap("consent_type", consentType));
            return Collections.singletonMap("success", true);
        } catch (Exception e) {
            log.severe(e.toString());
            return Collections.singletonMap("success", false);
        }
    }
}