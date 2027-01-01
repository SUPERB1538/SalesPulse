package com.insurepulse.knowledge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.insurepulse.identity.AccountService;
import com.insurepulse.qa.QaService;
import com.insurepulse.qa.QaToolClient;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.context.WebApplicationContext;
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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"AI_PORT=1", "QA_TOOL_PASSWORD=" + QaToolClient.SECRET})
@EnabledIfEnvironmentVariable(named = "INSUREPULSE_INTEGRATION_TESTS", matches = "true")
@Transactional
class KnowledgeIntegrationTest {
    @Autowired DSLContext sql;
    @Autowired AccountService accounts;
    @MockitoBean JwtDecoder decoder;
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

    @Autowired SearchQueue search;
    @Autowired PublicationService releases;

    private SearchQueue.Job index(UUID document) {
        var vector = vectors.claim();
        assertThat(vector.document()).isEqualTo(document);
        assertThat(vectors.finish(vector.lease(), vector.model(), List.of(
                new VectorQueue.Span(1, 2, 0, 4), new VectorQueue.Span(3, 3, 0, 3)))).isTrue();
        sql.execute("UPDATE document_ingest SET search_after = '-infinity' WHERE tenant_id = ?", tenant);
        var job = search.claim();
        assertThat(job.document()).isEqualTo(document);
        assertThat(job.chunks()).extracting(SearchQueue.Chunk::body).containsExactly("条件\n保障范围", "第二页");
        return job;
    }

    private void ready(UUID document) {
        var job = index(document);
        var ids = job.chunks().stream().map(SearchQueue.Chunk::id).toList();
        assertThat(search.finish(job.lease(), ids)).isTrue();
        assertThat(search.finish(job.lease(), ids)).isFalse();
        sql.fetchOne("SELECT set_config('insurepulse.dispatch', 'off', true)");
    }

    private void change(UUID who, UUID document, int version, String action) {
        releases.change(issuer, who.toString(), base, document, version, action + version,
                new PublicationService.Command(PublicationService.Action.valueOf(action), null));
    }

    private void grantReview(UUID document) {
        sql.execute("INSERT INTO document_acl VALUES (?, ?, ?, 'allow')", tenant, document, reader);
        sql.execute("INSERT INTO document_reviewer VALUES (?, ?, ?)", tenant, document, reader);
    }

    private void publish(UUID document, int version) {
        change(owner, document, version, "SUBMIT");
        change(reader, document, version, "APPROVE");
        change(owner, document, version, "PUBLISH");
    }

    @Test
    void incompleteOrExpiredReportsCannotReleaseText() {
        var doc = parsed();
        var job = index(doc);
        assertThat(search.finish(job.lease(), List.of(job.chunks().get(0).id()))).isFalse();
        sql.execute("UPDATE document_ingest SET search_after = '-infinity' WHERE tenant_id = ?", tenant);
        var next = search.claim();
        sql.execute("UPDATE document_ingest SET search_until = now() WHERE search_lease = ?", next.lease());
        assertThat(search.finish(next.lease(), null)).isFalse();
        var fresh = search.claim();
        sql.execute("INSERT INTO document_acl VALUES (?, ?, ?, 'deny')", tenant, doc, owner);
        assertThat(search.finish(fresh.lease(), job.chunks().stream().map(SearchQueue.Chunk::id).toList())).isFalse();
        assertThat(sql.fetchSingle("SELECT search_state FROM document_ingest WHERE tenant_id = ?", tenant)
                .get(0, String.class)).isEqualTo("FAILED");
    }

    @Test
    void reviewRequiresAnIndependentAssignedReaderAndBothIndexes() {
        var doc = parsed();
        assertThatThrownBy(() -> change(owner, doc, 1, "SUBMIT")).isInstanceOf(ResponseStatusException.class);
        ready(doc);
        change(owner, doc, 1, "SUBMIT");
        assertThat(releases.published(issuer, owner.toString(), base, null)).isEmpty();
        assertThatThrownBy(() -> change(owner, doc, 1, "PUBLISH")).isInstanceOf(ResponseStatusException.class);
        sql.execute("INSERT INTO document_reviewer VALUES (?, ?, ?)", tenant, doc, owner);
        assertThatThrownBy(() -> change(owner, doc, 1, "APPROVE")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> change(reader, doc, 1, "APPROVE")).isInstanceOf(ResponseStatusException.class);
        grantReview(doc);
        assertThat(releases.preview(issuer, reader.toString(), base, doc, 1, 0)).hasSize(2);
        change(reader, doc, 1, "REJECT");
        assertThatThrownBy(() -> change(owner, doc, 1, "PUBLISH")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> releases.preview(issuer, reader.toString(), base, doc, 1, 0))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void publicationRechecksReviewAccessAndReaderDeny() {
        var doc = parsed();
        ready(doc);
        grantReview(doc);
        change(owner, doc, 1, "SUBMIT");
        change(reader, doc, 1, "APPROVE");
        sql.execute("DELETE FROM document_reviewer WHERE tenant_id = ?", tenant);
        assertThatThrownBy(() -> change(owner, doc, 1, "PUBLISH")).isInstanceOf(ResponseStatusException.class);
        sql.execute("INSERT INTO document_reviewer VALUES (?, ?, ?)", tenant, doc, reader);
        change(owner, doc, 1, "PUBLISH");
        change(owner, doc, 1, "PUBLISH");
        assertThat(releases.resolve(issuer, reader.toString(), base, doc, 1, 1).body()).isEqualTo("条件\n保障范围");
        sql.execute("INSERT INTO document_acl VALUES (?, ?, ?, 'deny')", tenant, doc, reader);
        assertThat(releases.published(issuer, reader.toString(), base, null)).isEmpty();
        assertThatThrownBy(() -> releases.resolve(issuer, reader.toString(), base, doc, 1, 1))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        accounts.activate(issuer, owner.toString());
        assertThat(sql.fetch("SELECT action FROM release_event")).hasSize(2);
        assertThat(sql.execute("DELETE FROM release_event WHERE tenant_id = ?", tenant)).isZero();
    }

    @Test
    void qaToolOnlyResolvesAnAuthorizedPublishedChunk(@Autowired QaService qa,
            @Autowired WebApplicationContext context) throws Exception {
        UUID doc = parsed();
        ready(doc);
        grantReview(doc);
        String subject = reader.toString();
        UUID id = qa.create(issuer, subject, UUID.randomUUID(), new QaService.NewThread("Terms")).id();
        qa.bind(issuer, subject, id, UUID.randomUUID(), new QaService.Bindings(1, List.of(base)));
        var client = new QaToolClient(context, issuer, subject, id, 2);
        client.issue(200);
        String path = "/documents/" + doc + "/versions/1/chunks/";
        client.read(path + 1, 404);
        publish(doc, 1);
        var scope = client.read("/scope", 200);
        assertThat(scope.get("tenantId").asString()).isEqualTo(tenant.toString());
        assertThat(scope.get("baseId").asString()).isEqualTo(base.toString());
        assertThat(scope.at("/documents/0/id").asString()).isEqualTo(doc.toString());
        assertThat(scope.at("/documents/0/version").asInt()).isOne();
        assertThat(client.read("/scope?afterDocument=" + doc, 200).get("documents").size()).isZero();
        assertThat(client.read("/latest", 200).get("feedback").size()).isZero();
        var source = client.read(path + 1, 200);
        assertThat(source.get("chunkId").asString()).isEqualTo(tenant + ":" + doc + ":1:1");
        assertThat(source.get("body").asString()).isEqualTo("条件\n保障范围");
        assertThat(client.read(path + 2, 200).get("page").asInt()).isEqualTo(2);
        client.read(path + 3, 404);
        client.read(path.replace("/versions/1", "/versions/2") + 1, 404);
        sql.execute("INSERT INTO document_acl VALUES (?, ?, ?, 'deny')", tenant, doc, reader);
        client.read(path + 1, 404);
        assertThat(client.read("/scope", 200).get("documents").size()).isZero();
        sql.execute("DELETE FROM document_acl WHERE tenant_id=? AND document_id=? AND effect='deny'", tenant, doc);
        client.read(path + 1, 200);
        change(owner, doc, 1, "WITHDRAW");
        client.read(path + 1, 404);
    }

    @Test
    void currentVersionSurvivesDraftAndSwitchesAtomicallyThenWithdraws() {
        var doc = parsed();
        ready(doc);
        grantReview(doc);
        publish(doc, 1);
        upload(doc, "next", "新版本");
        assertThat(releases.resolve(issuer, reader.toString(), base, doc, 1, 2).page()).isEqualTo(2);
        sql.fetchOne("SELECT set_config('insurepulse.dispatch', 'on', true)");
        sql.execute("""
                UPDATE document_ingest SET available_at = '-infinity', vector_after = '-infinity'
                WHERE tenant_id = ? AND version_no = 2
                """, tenant);
        var lease = queue.reserve();
        assertThat(queue.scanned(lease.lease())).isTrue();
        String parts = sql.fetchSingle("SELECT parts::text FROM document_ingest WHERE tenant_id = ? AND version_no = 1",
                tenant).get(0, String.class);
        assertThat(queue.finish(lease.lease(), "PARSED", parts)).isTrue();
        ready(doc);
        assertThat(releases.published(issuer, reader.toString(), base, null))
                .extracting(PublicationService.Publication::version).containsExactly(1);
        publish(doc, 2);
        assertThat(releases.published(issuer, reader.toString(), base, null))
                .extracting(PublicationService.Publication::version).containsExactly(2);
        assertThatThrownBy(() -> releases.resolve(issuer, reader.toString(), base, doc, 1, 1))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(sql.fetchSingle("SELECT replaces FROM document_release WHERE version_no = 2")
                .get(0, Integer.class)).isEqualTo(1);
        change(owner, doc, 2, "WITHDRAW");
        assertThat(releases.published(issuer, reader.toString(), base, null)).isEmpty();
        assertThatThrownBy(() -> releases.resolve(issuer, reader.toString(), base, doc, 2, 1))
                .isInstanceOf(ResponseStatusException.class);
        sql.fetchOne("SELECT set_config('insurepulse.dispatch', 'on', true)");
        sql.execute("UPDATE document_ingest SET search_after = '-infinity' WHERE tenant_id = ?", tenant);
        for (int n = 0; n < 2; n++) {
            var purge = search.claim();
            assertThat(purge.purge()).isTrue();
            assertThat(purge.document()).isEqualTo(doc);
            assertThat(purge.chunks()).isEmpty();
            assertThat(search.finish(purge.lease(), List.of())).isTrue();
        }
        assertThat(knowledge.versions(issuer, owner.toString(), base, doc, null)).hasSize(2);
    }

    @Test
    void validUntilAndActionParticipateInIdempotency() {
        var doc = parsed();
        ready(doc);
        grantReview(doc);
        change(owner, doc, 1, "SUBMIT");
        change(reader, doc, 1, "APPROVE");
        var until = java.time.OffsetDateTime.now().plusDays(1).withNano(0);
        var publish = new PublicationService.Command(PublicationService.Action.PUBLISH, until);
        releases.change(issuer, owner.toString(), base, doc, 1, "publication", publish);
        releases.change(issuer, owner.toString(), base, doc, 1, "publication", publish);
        assertThat(releases.published(issuer, reader.toString(), base, null).get(0).validUntil().toInstant())
                .isEqualTo(until.toInstant());
        for (var conflict : List.of(new PublicationService.Command(PublicationService.Action.PUBLISH, until.plusDays(1)),
                new PublicationService.Command(PublicationService.Action.WITHDRAW, null))) {
            assertThatThrownBy(() -> releases.change(issuer, owner.toString(), base, doc, 1, "publication", conflict))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        }
    }

    @Test
    void expiredPublicationIsHiddenBeforePhysicalCleanup() {
        var doc = parsed();
        ready(doc);
        grantReview(doc);
        publish(doc, 1);
        sql.execute("""
                UPDATE document_release SET valid_from = now() - interval '2 days', valid_until = now()
                WHERE tenant_id = ?
                """, tenant);
        assertThat(releases.published(issuer, reader.toString(), base, null)).isEmpty();
        assertThatThrownBy(() -> releases.resolve(issuer, owner.toString(), base, doc, 1, 1))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(knowledge.versions(issuer, owner.toString(), base, doc, null).get(0).releaseState())
                .isEqualTo("EXPIRED");
    }

    @Autowired DownloadController downloads;
    @Autowired org.springframework.transaction.support.TransactionTemplate tx;

    private org.springframework.security.oauth2.jwt.Jwt token(UUID who) {
        return org.springframework.security.oauth2.jwt.Jwt.withTokenValue("test").header("alg", "RS256")
                .claim("iss", issuer).subject(who.toString()).build();
    }

    @Test
    void originalsRequireDownloadActionLiveAclAndCurrentPublication() {
        var doc = parsed();
        ready(doc);
        grantReview(doc);
        assertThatThrownBy(() -> downloads.download(token(owner), base, doc, 1))
                .isInstanceOf(ResponseStatusException.class);
        publish(doc, 1);
        assertThatThrownBy(() -> downloads.download(token(reader), base, doc, 1))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        sql.execute("INSERT INTO role_action VALUES (?, 'staff', 'knowledge.download')", tenant);
        assertThat(knowledge.documents(issuer, reader.toString(), base, null).get(0).canDownload()).isTrue();
        assertThat(downloads.download(token(reader), base, doc, 1).getBody())
                .isEqualTo("产品说明".getBytes(StandardCharsets.UTF_8));
        sql.execute("INSERT INTO document_acl VALUES (?, ?, ?, 'deny')", tenant, doc, reader);
        assertThatThrownBy(() -> downloads.download(token(reader), base, doc, 1))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(sql.fetch("SELECT outcome FROM document_download_event").into(String.class))
                .containsExactlyInAnyOrder("AUTHORIZED", "DENIED", "DENIED");
        assertThat(sql.execute("DELETE FROM document_download_event")).isZero();
        change(owner, doc, 1, "WITHDRAW");
        assertThatThrownBy(() -> downloads.download(token(owner), base, doc, 1))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void corruptOriginalAndRevocationDuringStorageReadFailClosed() throws Exception {
        var doc = parsed();
        ready(doc);
        grantReview(doc);
        publish(doc, 1);
        sql.execute("INSERT INTO role_action VALUES (?, 'staff', 'knowledge.download')", tenant);
        var mock = org.mockito.Mockito.mock(QuarantineStorage.class);
        var controller = new DownloadController(tx, sql, accounts, mock);
        org.mockito.Mockito.when(mock.read(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn("错误内容".getBytes(StandardCharsets.UTF_8))
                .thenThrow(new java.io.IOException())
                .thenAnswer(call -> {
                    sql.execute("INSERT INTO document_acl VALUES (?, ?, ?, 'deny')", tenant, doc, reader);
                    return "产品说明".getBytes(StandardCharsets.UTF_8);
                });
        for (int status : List.of(503, 503, 404)) {
            assertThatThrownBy(() -> controller.download(token(reader), base, doc, 1))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(status));
        }
        assertThat(sql.fetch("SELECT outcome FROM document_download_event").into(String.class))
                .containsExactlyInAnyOrder("CORRUPT", "UNAVAILABLE", "DENIED");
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
