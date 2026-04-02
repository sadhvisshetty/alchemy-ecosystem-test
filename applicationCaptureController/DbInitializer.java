package com.example.loanprocessing;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;

import javax.annotation.PostConstruct;
import javax.sql.DataSource;
import java.io.File;
import java.sql.Connection;
import java.sql.Statement;

@Configuration
public class DbInitializer {

    private final DataSource dataSource;

    @Autowired
    public DbInitializer(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @PostConstruct
    public void init() throws Exception {
        // Ensure doc store and enc key file handled elsewhere
        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS applications (id TEXT PRIMARY KEY, app_id TEXT, payload TEXT, status TEXT, created_at TEXT, updated_at TEXT, idempotency_key TEXT, actor_id TEXT, product_code TEXT, encrypted_fields TEXT)");
            st.execute("CREATE TABLE IF NOT EXISTS documents (doc_id TEXT PRIMARY KEY, app_id TEXT, filename TEXT, doc_type TEXT, path TEXT, uploaded_at TEXT, actor_id TEXT, status TEXT, metadata TEXT)");
            st.execute("CREATE TABLE IF NOT EXISTS audits (audit_id TEXT PRIMARY KEY, app_id TEXT, actor_id TEXT, action TEXT, details TEXT, timestamp TEXT, hash TEXT)");
            st.execute("CREATE TABLE IF NOT EXISTS bureau (id TEXT PRIMARY KEY, app_id TEXT, reference_id TEXT, attributes TEXT, raw_report TEXT, status TEXT, attempts INTEGER, next_retry_at TEXT)");
            st.execute("CREATE TABLE IF NOT EXISTS consent (id TEXT PRIMARY KEY, app_id TEXT, consent_type TEXT, granted_at TEXT, actor_id TEXT, details TEXT)");
            conn.commit();
        }
        // Ensure doc store directory exists
        File ds = new File(ConfigConstants.DOC_STORE);
        if (!ds.exists()) {
            ds.mkdirs();
        }
    }
}