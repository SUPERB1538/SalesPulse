package com.insurepulse;

import java.io.File;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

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

    @DynamicPropertySource
    static void toolSecret(DynamicPropertyRegistry properties) {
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

    private void runBrowser(int port, DSLContext sql, String script) throws Exception {
        assertThat(sql.fetchValue("SELECT current_database()")).isEqualTo(System.getenv("POSTGRES_DB"));
        String tenant = sql.fetchSingle("SELECT tenant_id FROM organization WHERE code='insurepulse-local'")
                .get(0).toString();
        var log = new File("target/" + script + ".log");
        var runner = new ProcessBuilder("node", "scripts/" + script + ".mjs")
                .directory(new File("../../../Frontend/insurepulse-web"))
                .redirectErrorStream(true).redirectOutput(log);
        runner.environment().put("API_PORT", Integer.toString(port));
        runner.environment().put("TEST_TENANT", tenant);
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
