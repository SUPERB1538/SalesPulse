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

    @Autowired IngestQueue queue;
    @Autowired QuarantineStorage storage;
    @Autowired tools.jackson.databind.ObjectMapper json;

    private UUID queued() {
        UUID id = upload(null, "worker", "产品说明").documentId();
        // Prioritize only this uncommitted test fixture, even with a local demo queue.
        sql.fetchOne("SELECT set_config('insurepulse.dispatch', 'on', true)");
        sql.execute("UPDATE document_ingest SET available_at = '-infinity' WHERE tenant_id = ?", tenant);
        sql.fetchOne("SELECT set_config('insurepulse.dispatch', 'off', true)");
        return id;
    }

    private String state(UUID document) {
        return sql.fetchSingle("SELECT state FROM document_ingest WHERE tenant_id = ? AND document_id = ? AND version_no = 1",
                tenant, document).get(0, String.class);
    }

    @Test
    void cannotReportBeforeScanOrReplayAResult() {
        UUID document = queued();
        var source = queue.reserve();
        assertThat(source.document()).isEqualTo(document);
        assertThat(queue.finish(source.lease(), "PARSE_FAILED", null)).isFalse();
        assertThat(queue.scanned(source.lease())).isTrue();
        assertThat(queue.finish(source.lease(), "PARSED", "[{\"text\":\"产品说明\"}]")).isTrue();
        assertThat(queue.finish(source.lease(), "PARSE_FAILED", null)).isFalse();
        assertThat(state(document)).isEqualTo("PARSED");
        sql.fetchOne("SELECT set_config('insurepulse.dispatch', 'off', true)");
        accounts.activate(issuer, reader.toString());
        assertThat(sql.fetch("SELECT parts FROM document_ingest")).isEmpty();
    }

    @Test
    void expiresLeaseAndRejectsRevokedOrSupersededWork() {
        UUID document = queued();
        var old = queue.reserve();
        sql.execute("UPDATE document_ingest SET lease_until = now() - interval '1 second' WHERE lease_id = ?", old.lease());
        var fresh = queue.reserve();
        assertThat(fresh.lease()).isNotEqualTo(old.lease());
        assertThat(queue.scanned(old.lease())).isFalse();
        assertThat(queue.scanned(fresh.lease())).isTrue();
        upload(document, "new", "第二版");
        assertThat(queue.finish(fresh.lease(), "NEEDS_REVIEW", null)).isFalse();
        assertThat(state(document)).isEqualTo("SUPERSEDED");
        sql.execute("UPDATE document_ingest SET available_at = '-infinity' WHERE tenant_id = ?", tenant);
        var current = queue.reserve();
        sql.execute("INSERT INTO document_acl VALUES (?, ?, ?, 'deny')", tenant, document, owner);
        assertThat(queue.scanned(current.lease())).isFalse();
        assertThat(sql.fetchSingle("SELECT state FROM document_ingest WHERE tenant_id = ? AND version_no = 2",
                tenant).get(0, String.class)).isEqualTo("ACCESS_REVOKED");
    }

    @Test
    void scannerOutageRetriesAndDetectionNeverExposesTheOriginal() throws Exception {
        UUID document = queued();
        var scanner = org.mockito.Mockito.mock(VirusScanner.class);
        org.mockito.Mockito.when(scanner.clean(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new java.io.IOException()).thenReturn(false);
        var controller = new IngestController(queue, storage, scanner, json);
        assertThatThrownBy(controller::claim).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode().value()).isEqualTo(503));
        assertThat(state(document)).isEqualTo("PENDING_SCAN");
        sql.execute("UPDATE document_ingest SET available_at = '-infinity' WHERE tenant_id = ?", tenant);
        var result = controller.claim();
        assertThat(result.getStatusCode().value()).isEqualTo(204);
        assertThat(result.getBody()).isNull();
        assertThat(state(document)).isEqualTo("REJECTED");
    }

    @Autowired VectorQueue vectors;

    private UUID parsed() {
        UUID document = queued();
        var source = queue.reserve();
        assertThat(source.document()).isEqualTo(document);
        assertThat(queue.scanned(source.lease())).isTrue();
        var parts = List.of(new IngestController.Part(1, 1, "heading", "条件"),
                new IngestController.Part(1, 2, "paragraph", "保障范围"),
                new IngestController.Part(2, 3, "paragraph", "第二页"));
        assertThat(queue.finish(source.lease(), "PARSED", json.writeValueAsString(parts))).isTrue();
        sql.execute("UPDATE document_ingest SET vector_after = '-infinity' WHERE tenant_id = ?", tenant);
        return document;
    }

    @Test
    void chunksInheritLiveAclAndPointToTheExactSource() {
        UUID document = parsed();
        var job = vectors.claim();
        assertThat(job.document()).isEqualTo(document);
        assertThat(job.base()).isEqualTo(base);
        var spans = List.of(new VectorQueue.Span(1, 2, 0, 4), new VectorQueue.Span(3, 3, 0, 3));
        assertThat(vectors.finish(job.lease(), job.model(), spans)).isTrue();
        assertThat(vectors.finish(job.lease(), job.model(), spans)).isFalse();
        sql.fetchOne("SELECT set_config('insurepulse.dispatch', 'off', true)");
        var rows = sql.fetch("SELECT chunk_id, page, body FROM document_chunk ORDER BY ordinal");
        assertThat(rows.getValues("body", String.class)).containsExactly("条件\n保障范围", "第二页");
        assertThat(rows.getValues("page", Integer.class)).containsExactly(1, 2);
        assertThat(rows.get(0).get("chunk_id")).isEqualTo(tenant + ":" + document + ":1:1");

        accounts.activate(issuer, reader.toString());
        assertThat(sql.fetch("SELECT * FROM document_chunk")).isEmpty();
        sql.execute("INSERT INTO document_acl VALUES (?, ?, ?, 'allow')", tenant, document, reader);
        assertThat(sql.fetch("SELECT * FROM document_chunk")).hasSize(2);
        sql.execute("INSERT INTO document_acl VALUES (?, ?, ?, 'deny')", tenant, document, reader);
        assertThat(sql.fetch("SELECT * FROM document_chunk")).isEmpty();
        upload(document, "replace", "新版本");
        assertThat(sql.fetch("SELECT * FROM document_chunk")).isEmpty();
    }

    @Test
    void vectorCompletionRejectsChangedSourceAndExpiredLease() {
        UUID document = parsed();
        var first = vectors.claim();
        sql.execute("UPDATE document_ingest SET vector_until = now() WHERE vector_lease = ?", first.lease());
        var next = vectors.claim();
        assertThat(next.lease()).isNotEqualTo(first.lease());
        assertThat(vectors.finish(first.lease(), null, null)).isFalse();
        upload(document, "replacement", "新内容");
        assertThat(vectors.finish(next.lease(), next.model(), List.of())).isFalse();
        assertThat(sql.fetchSingle("SELECT vector_state FROM document_ingest WHERE tenant_id = ? AND version_no = 1",
                tenant).get(0, String.class)).isEqualTo("SKIPPED");
        assertThat(sql.fetch("SELECT * FROM document_chunk")).isEmpty();
    }

    @Test
    void vectorFailureRequeuesWithoutChangingParsedText() {
        UUID document = parsed();
        var job = vectors.claim();
        assertThat(vectors.finish(job.lease(), null, null)).isTrue();
        assertThat(state(document)).isEqualTo("PARSED");
        assertThat(sql.fetchSingle("SELECT vector_state FROM document_ingest WHERE tenant_id = ?", tenant)
                .get(0, String.class)).isEqualTo("PENDING");
    }

    @Test
    void rejectsCrossPageOrIncompleteChunkMapping() {
        parsed();
        var job = vectors.claim();
        assertThatThrownBy(() -> vectors.finish(job.lease(), job.model(), List.of(new VectorQueue.Span(1, 3, 0, 3))))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        assertThat(sql.fetch("SELECT * FROM document_chunk")).isEmpty();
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
