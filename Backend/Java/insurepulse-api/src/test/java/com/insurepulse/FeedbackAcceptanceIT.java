package com.insurepulse;

import java.io.File;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.insurepulse.identity.AccountService;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** Opt in with dev.ps1 feedback-e2e or qa-e2e. Never poll a developer's queue. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local-seed")
@EnabledIfEnvironmentVariable(named = "POSTGRES_DB", matches = "insurepulse_w4_[0-9a-f]{32}")
class FeedbackAcceptanceIT {
    private static final String TOOL_KEY = UUID.randomUUID().toString();

    private static int aiPort;

    @DynamicPropertySource
    static void toolSecret(DynamicPropertyRegistry properties) {
        try (var socket = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            aiPort = socket.getLocalPort();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        properties.add("AI_PORT", () -> aiPort);
        properties.add("QA_TOOL_PASSWORD", () -> TOOL_KEY);
    }

    @Test
    void realUsersAndBothSearchEngines(@LocalServerPort int port, @Autowired DSLContext sql) throws Exception {
        runBrowser(port, sql, "publication-smoke");
    }

    @Test
    void qaWorkspace(@LocalServerPort int port, @Autowired DSLContext sql) throws Exception {
        runBrowser(port, sql, "qa-smoke");
    }

    // Start this retrieval fixture at the parsed-text boundary. No uploaded file or storage object.
    private UUID parsedExample(DSLContext db, UUID tenant) {
        return db.transactionResult(configuration -> {
            var sql = configuration.dsl();
            var library = sql.fetchSingle("""
                    SELECT k.base_id, m.account_id FROM knowledge_member k JOIN team_membership m
                      ON m.tenant_id=k.tenant_id AND m.id=k.membership_id
                    WHERE k.tenant_id=? AND k.can_upload
                    """, tenant);
            UUID owner = library.get("account_id", UUID.class);
            UUID base = library.get("base_id", UUID.class);
            UUID reviewer = sql.fetchSingle("""
                    SELECT m.account_id FROM knowledge_member k JOIN team_membership m
                      ON m.tenant_id=k.tenant_id AND m.id=k.membership_id
                    WHERE k.tenant_id=? AND k.base_id=? AND NOT k.can_upload
                    """, tenant, base).get(0, UUID.class);
            AccountService.bind(sql, tenant, owner);
            UUID doc = UUID.randomUUID();
            sql.execute("INSERT INTO document(tenant_id,id,base_id,owner_id) VALUES (?,?,?,?)", tenant, doc, base, owner);
            sql.execute("""
                    INSERT INTO document_version(tenant_id, document_id, version_no, uploaded_by,
                        request_key, filename, media_type, size_bytes, sha256, bucket, object_key)
                    VALUES (?, ?, 1, ?, 'qa-example', '演示条款.txt', 'text/plain', 1, repeat('0',64), 'fixture', ?)
                    """, tenant, doc, owner, doc.toString());
            sql.execute("INSERT INTO document_acl VALUES (?,?,?,'allow')", tenant, doc, reviewer);
            sql.execute("INSERT INTO document_reviewer VALUES (?,?,?)", tenant, doc, reviewer);
            sql.execute("""
                    INSERT INTO document_ingest(tenant_id,document_id,version_no,uploaded_by) VALUES (?,?,1,?)
                    """, tenant, doc, owner);
            sql.fetchOne("SELECT set_config('insurepulse.dispatch','on',true)");
            assertThat(sql.execute("""
                    UPDATE document_ingest SET state='PARSED', scanned_at=now(), parsed_at=now(),
                      parts='[{"page":null,"paragraph":1,"kind":"paragraph","text":"演示条款规定住院医疗保险免赔额为一千元。"}]'::jsonb
                    WHERE tenant_id=? AND document_id=?
                    """, tenant, doc)).isOne();
            return doc;
        });
    }

    private void runBrowser(int port, DSLContext sql, String script) throws Exception {
        assertThat(sql.fetchValue("SELECT current_database()")).isEqualTo(System.getenv("POSTGRES_DB"));
        String tenant = sql.fetchSingle("SELECT tenant_id FROM organization WHERE code='insurepulse-local'")
                .get(0).toString();
        var log = new File("target/" + script + ".log");
        var runner = new ProcessBuilder("node", "scripts/" + script + ".mjs")
                .directory(new File("../../../Frontend/insurepulse-web"))
                .redirectErrorStream(true).redirectOutput(log);
        runner.environment().put("API_PORT", Integer.toString(port));
        runner.environment().put("AI_PORT", Integer.toString(aiPort));
        runner.environment().put("TEST_TENANT", tenant);
        if (script.equals("publication-smoke")) {
            runner.environment().put("TEST_DOCUMENT", parsedExample(sql, UUID.fromString(tenant)).toString());
        }
        runner.environment().put("QA_TOOL_PASSWORD", TOOL_KEY);
        runner.environment().put("PYTHONUTF8", "1");
        var process = runner.start();
        try {
            assertThat(process.waitFor(5, TimeUnit.MINUTES)).as("Browser acceptance timeout").isTrue();
            System.out.print(Files.readString(log.toPath()));
            assertThat(process.exitValue()).isZero();
        } finally {
            if (process.isAlive()) process.destroy();
        }
    }
}
