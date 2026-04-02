package com.example.loanprocessing;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

@Service
public class AuditService {

    private final DataSource dataSource;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Logger log = Logger.getLogger(AuditService.class.getName());

    public AuditService(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public Map<String, Object> recordAuditEvent(String applicationId, String actorId, String action, Map<String, Object> details) {
        Map<String, Object> resp = new HashMap<>();
        try (Connection conn = dataSource.getConnection()) {
            String auditId = UUID.randomUUID().toString();
            String timestamp = Utils.nowIso();
            String detailsJson = mapper.writeValueAsString(details == null ? new HashMap<>() : details);
            String hashValue = UUID.nameUUIDFromBytes((applicationId + action + timestamp).getBytes()).toString().replace("-", "");
            String sql = "INSERT INTO audits (audit_id, app_id, actor_id, action, details, timestamp, hash) VALUES (?,?,?,?,?,?,?)";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, auditId);
                ps.setString(2, applicationId);
                ps.setString(3, actorId);
                ps.setString(4, action);
                ps.setString(5, detailsJson);
                ps.setString(6, timestamp);
                ps.setString(7, hashValue);
                ps.executeUpdate();
                conn.commit();
            }
            log.info(String.format("{\"correlation_id\":\"%s\",\"actor_id\":\"%s\",\"action\":\"%s\",\"ts\":\"%s\"}", applicationId, actorId, action, timestamp));
            resp.put("success", true);
            return resp;
        } catch (Exception e) {
            log.severe(e.toString());
            resp.put("success", false);
            return resp;
        }
    }
}