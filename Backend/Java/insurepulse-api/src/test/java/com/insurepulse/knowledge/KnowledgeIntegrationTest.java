package com.insurepulse.knowledge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.insurepulse.identity.AccountService;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.StatObjectArgs;
import io.minio.errors.ErrorResponseException;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "AI_PORT=1")
@EnabledIfEnvironmentVariable(named = "INSUREPULSE_INTEGRATION_TESTS", matches = "true")
@Transactional
class KnowledgeIntegrationTest {
    @Autowired DSLContext sql;
    @Autowired AccountService accounts;
    @Autowired KnowledgeService knowledge;
    @Value("${insurepulse.storage.bucket}") String bucket;
    private final UUID tenant = UUID.randomUUID();
    private final UUID base = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();
    private final UUID reader = UUID.randomUUID();
    private final String issuer = "https://knowledge.invalid/" + tenant;
    private final List<String> objects = new ArrayList<>();
    private MinioClient client;

    @BeforeEach
    void setup(@Value("${insurepulse.storage.endpoint}") String endpoint,
               @Value("${insurepulse.storage.access-key}") String access,
               @Value("${insurepulse.storage.secret-key}") String secret) {
        client = MinioClient.builder().endpoint(endpoint).credentials(access, secret).build();
        sql.execute("INSERT INTO organization VALUES (?, ?, 'Example')", tenant, tenant.toString());
        sql.execute("INSERT INTO department VALUES (?, ?, 'sales', 'Sales')", tenant, base);
        sql.execute("INSERT INTO team VALUES (?, ?, ?, 't', 'Team')", tenant, base, base);
        sql.execute("INSERT INTO role_template VALUES (?, 'staff', 'Staff')", tenant);
        sql.execute("INSERT INTO role_action VALUES (?, 'staff', 'knowledge.read'), (?, 'staff', 'knowledge.upload')",
                tenant, tenant);
        for (UUID actor : List.of(owner, reader)) {
            sql.execute("INSERT INTO account VALUES (?, ?, ?, ?, 'Staff', true)", tenant, actor, issuer, actor.toString());
            sql.execute("INSERT INTO team_membership (tenant_id, id, team_id, account_id) VALUES (?, ?, ?, ?)",
                    tenant, actor, base, actor);
            sql.execute("INSERT INTO account_role (tenant_id, membership_id, role_code) VALUES (?, ?, 'staff')",
                    tenant, actor);
        }
        accounts.activate(issuer, owner.toString());
        sql.execute("INSERT INTO knowledge_base (tenant_id, id, department_id, name) VALUES (?, ?, ?, 'Test')",
                tenant, base, base);
        sql.execute("INSERT INTO knowledge_member (tenant_id, base_id, membership_id, can_upload) VALUES "
                + "(?, ?, ?, true), (?, ?, ?, false)", tenant, base, owner, tenant, base, reader);
    }

    private KnowledgeService.Version upload(UUID document, String key, String text) {
        var file = new MockMultipartFile("file", "sample.txt", "text/plain", text.getBytes(StandardCharsets.UTF_8));
        return knowledge.upload(issuer, owner.toString(), base, document, key, file);
    }

    @Test
    void keepsIndependentOriginalsAndRemovesBothOnRollback() throws Exception {
        var first = upload(null, "first", "保险条款");
        assertThat(upload(null, "first", "保险条款")).isEqualTo(first);
        var second = upload(first.documentId(), "second", "第二版");
        assertThat(second.state()).isEqualTo("PENDING_SCAN");
        assertThat(second.version()).isEqualTo(2);
        assertThat(knowledge.documents(issuer, owner.toString(), base, null)).containsExactly(second);
        assertThat(knowledge.versions(issuer, owner.toString(), base, first.documentId(), null))
                .containsExactly(second, first);
        objects.addAll(sql.fetch("SELECT object_key FROM document_version ORDER BY version_no").into(String.class));
        assertThat(objects).hasSize(2).doesNotHaveDuplicates();
        assertThat(original(objects.get(0))).isEqualTo("保险条款");
        assertThat(original(objects.get(1))).isEqualTo("第二版");
        assertThat(sql.execute("UPDATE document_version SET filename = 'other.txt' WHERE tenant_id = ?", tenant)).isZero();
        assertThat(sql.execute("DELETE FROM document_version WHERE tenant_id = ?", tenant)).isZero();
        assertThatThrownBy(() -> upload(null, "first", "不同内容"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
    }

    private String original(String key) throws Exception {
        try (var response = client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build())) {
            return new String(response.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @AfterTransaction
    void rollbackLeavesNoOrphans() {
        for (String key : objects) {
            assertThatThrownBy(() -> client.statObject(StatObjectArgs.builder().bucket(bucket).object(key).build()))
                    .isInstanceOfSatisfying(ErrorResponseException.class,
                            e -> assertThat(e.response().code()).isEqualTo(404));
        }
    }

    @Test
    void membershipAloneDoesNotGrantReadAndDenyWinsAtEveryLayer() {
        UUID document = upload(null, "acl", "Private").documentId();
        assertThat(knowledge.documents(issuer, reader.toString(), base, null)).isEmpty();
        sql.execute("INSERT INTO document_acl VALUES (?, ?, ?, 'allow')", tenant, document, reader);
        assertThat(knowledge.documents(issuer, reader.toString(), base, null)).hasSize(1);
        sql.execute("INSERT INTO document_acl VALUES (?, ?, ?, 'deny'), (?, ?, ?, 'deny')",
                tenant, document, reader, tenant, document, owner);
        for (UUID user : List.of(owner, reader)) {
            accounts.activate(issuer, user.toString());
            assertThat(sql.fetch("SELECT * FROM document")).isEmpty();
            assertThat(sql.fetch("SELECT * FROM document_version")).isEmpty();
            assertThat(sql.fetch("SELECT * FROM document_ingest")).isEmpty();
        }
        assertThatThrownBy(() -> knowledge.versions(issuer, owner.toString(), base, document, null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
    }

    @Test
    void rechecksDepartmentAndRoleEvenWhenTheLibraryGrantRemains() {
        assertThat(knowledge.libraries(issuer, owner.toString())).singleElement()
                .satisfies(k -> assertThat(k.canUpload()).isTrue());
        sql.execute("DELETE FROM role_action WHERE tenant_id = ? AND action_code = 'knowledge.upload'", tenant);
        assertThat(knowledge.libraries(issuer, owner.toString())).singleElement()
                .satisfies(k -> assertThat(k.canUpload()).isFalse());
        UUID other = UUID.randomUUID();
        sql.execute("INSERT INTO department VALUES (?, ?, 'other', 'Other')", tenant, other);
        sql.execute("INSERT INTO team VALUES (?, ?, ?, 'other', 'Other')", tenant, other, other);
        sql.execute("UPDATE team_membership SET team_id = ? WHERE tenant_id = ? AND id = ?", other, tenant, reader);
        assertThat(knowledge.libraries(issuer, reader.toString())).isEmpty();
        sql.execute("UPDATE account SET enabled = false WHERE tenant_id = ? AND id = ?", tenant, owner);
        assertThatThrownBy(() -> knowledge.libraries(issuer, owner.toString()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
    }

    @Test
    void rejectsWrongTenantMissingContextExpiredMembershipAndReadOnlyUpload() {
        sql.fetchOne("SELECT set_config('insurepulse.account_id', '', true)");
        assertThat(sql.fetch("SELECT * FROM knowledge_base")).isEmpty();
        accounts.activate(issuer, owner.toString());
        sql.fetchOne("SELECT set_config('insurepulse.tenant_id', ?, true)", UUID.randomUUID().toString());
        assertThat(sql.fetch("SELECT * FROM knowledge_base")).isEmpty();
        sql.execute("""
                UPDATE knowledge_member SET valid_from = now() - interval '2 days', valid_until = now()
                WHERE tenant_id = ? AND membership_id = ?
                """, tenant, owner);
        assertThat(knowledge.libraries(issuer, owner.toString())).isEmpty();
        assertThat(knowledge.libraries(issuer, reader.toString())).singleElement()
                .satisfies(k -> assertThat(k.canUpload()).isFalse());
        assertThatThrownBy(() -> knowledge.upload(issuer, reader.toString(), base, null, "x", null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
    }
}
