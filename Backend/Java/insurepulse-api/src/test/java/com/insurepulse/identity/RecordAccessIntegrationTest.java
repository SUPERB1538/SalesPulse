package com.insurepulse.identity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import com.insurepulse.qa.QaService;
import com.insurepulse.qa.QaToolClient;
import com.insurepulse.feedback.DraftService;
import com.insurepulse.feedback.DraftService.DraftInput;
import com.insurepulse.feedback.FeedbackIndexQueue;
import com.insurepulse.feedback.FeedbackService;
import com.insurepulse.feedback.FeedbackService.Confirmation;
import com.insurepulse.feedback.FeedbackService.IndexState;
import com.insurepulse.feedback.SuggestionClient;
import com.insurepulse.feedback.SuggestionController;
import org.jooq.DSLContext;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "AI_PORT=1", "QA_TOOL_PASSWORD=" + QaToolClient.SECRET, "INGEST_WORKER_PASSWORD=synthetic-credential-for-worker-tests-only"})
@EnabledIfEnvironmentVariable(named = "INSUREPULSE_INTEGRATION_TESTS", matches = "true")
@Transactional
class RecordAccessIntegrationTest {
    @Autowired DSLContext sql;
    @Autowired RecordAccessService service;
    @Autowired QaService qa;
    @Autowired DraftService drafts;
    @Autowired FeedbackService published;
    @MockitoBean JwtDecoder decoder;
    @Autowired StringRedisTemplate redis;
    private final UUID tenant = UUID.randomUUID();
    private final UUID team = UUID.randomUUID();
    private final String issuer = "https://rls.invalid/" + tenant;
    private UUID a, b, lead, admin;

    @BeforeEach
    void directory() {
        sql.execute("INSERT INTO organization (tenant_id, code, name) VALUES (?, ?, 'Test')", tenant, tenant.toString());
        sql.execute("INSERT INTO department (tenant_id, id, code, name) VALUES (?, ?, 'd', 'Dept')", tenant, team);
        sql.execute("INSERT INTO team (tenant_id, id, department_id, code, name) VALUES (?, ?, ?, 't', 'Team')",
                tenant, team, team);
        sql.execute("INSERT INTO role_template VALUES (?, 'sales', 'Sales')", tenant);
        sql.execute("INSERT INTO role_action VALUES (?, 'sales', 'followup.read'), (?, 'sales', 'followup.create')",
                tenant, tenant);
        lead = member("lead", null, "A1");
        a = member("a", lead, "A0");
        b = member("b", lead, "A0");
        admin = member("admin", null, null);
        record(a);
        record(b);
        record(member("peer", null, "A0"));
        sql.fetchOne("SELECT set_config('insurepulse.account_id', '', true)");
    }

    private UUID member(String name, UUID manager, String scope) {
        UUID id = UUID.randomUUID();
        sql.execute("INSERT INTO account (tenant_id, id, issuer, subject, display_name) VALUES (?, ?, ?, ?, ?)",
                tenant, id, issuer, name, name);
        sql.execute("""
                INSERT INTO team_membership (tenant_id, id, team_id, account_id, manager_account_id, manager_membership_id)
                VALUES (?, ?, ?, ?, ?, ?)
                """, tenant, id, team, id, manager, manager);
        sql.execute("INSERT INTO account_role (tenant_id, membership_id, role_code) VALUES (?, ?, 'sales')", tenant, id);
        if (scope != null) {
            sql.execute("INSERT INTO scope_grant (tenant_id, membership_id, scope_code) VALUES (?, ?, ?)",
                    tenant, id, scope);
        }
        return id;
    }

    private void record(UUID id) {
        AccountService.bind(sql, tenant, id);
        sql.execute("""
                INSERT INTO access_record (tenant_id, id, owner_membership_id, title, detail)
                VALUES (?, ?, ?, 'Example', 'Private')
                """, tenant, id, id);
    }

    private UUID qaLibrary() {
        AccountService.bind(sql, tenant, a);
        sql.execute("INSERT INTO role_action VALUES (?, 'sales','knowledge.read'), (?, 'sales','knowledge.upload')",
                tenant, tenant);
        UUID base = UUID.randomUUID();
        sql.execute("INSERT INTO knowledge_base (tenant_id,id,department_id,name) VALUES (?,?,?,'Library')",
                tenant, base, team);
        sql.execute("INSERT INTO knowledge_member (tenant_id,base_id,membership_id) VALUES (?,?,?), (?,?,?)",
                tenant, base, a, tenant, base, lead);
        return base;
    }

    private UUID boundThread(String user, UUID base) {
        var thread = qa.create(issuer, user, UUID.randomUUID(), new QaService.NewThread("QA"));
        return qa.bind(issuer, user, thread.id(), UUID.randomUUID(), new QaService.Bindings(1, List.of(base))).id();
    }

    @Test
    void qaToolsRequireBothCredentialsAndTheExactLiveThread(@Autowired WebApplicationContext context) throws Exception {
        UUID base = qaLibrary();
        UUID id = qa.create(issuer, "a", UUID.randomUUID(), new QaService.NewThread("Empty")).id();
        new QaToolClient(context, issuer, "a", id, 1).issue(409);
        qa.bind(issuer, "a", id, UUID.randomUUID(), new QaService.Bindings(1, List.of(base)));
        new QaToolClient(context, issuer, "lead", id, 2).issue(404);
        var client = new QaToolClient(context, issuer, "a", id, 2);
        String key = QaToolClient.SECRET;
        client.mvc.perform(post(client.path + "/grant").header("Authorization", "Bearer a"))
                .andExpect(status().isForbidden());
        client.mvc.perform(post(client.path + "/grant").header("X-QA-Key", key))
                .andExpect(status().isUnauthorized());
        String grant = client.issue(200);
        client.mvc.perform(get(client.path + "/scope").header("X-QA-Key", key)).andExpect(status().isForbidden());
        client.mvc.perform(get(client.path + "/scope").header("X-QA-Grant", grant))
                .andExpect(status().isUnauthorized());
        client.mvc.perform(get(client.path + "/scope").header("X-QA-Key", key).header("X-QA-Grant", grant)
                .header("Authorization", "Bearer lead")).andExpect(status().isForbidden());
        client.mvc.perform(get(client.path.replace(id.toString(), UUID.randomUUID().toString()) + "/latest")
                .header("X-QA-Key", key).header("X-QA-Grant", grant)).andExpect(status().isForbidden());
        client.mvc.perform(get(client.path.replace("/versions/2", "/versions/1") + "/scope")
                .header("X-QA-Key", key).header("X-QA-Grant", grant)).andExpect(status().isForbidden());
        client.read("/latest?limit=51", 400);
        client.read("/latest?limit=0", 400);
        qa.bind(issuer, "a", id, UUID.randomUUID(), new QaService.Bindings(2, List.of()));
        client.read("/scope", 409);
        client.read("/latest", 409);
        client.issue(409);
    }

    @Test
    void qaLatestIsIndependentOfIndexingAndEvidenceRejectsOldRevisions(
            @Autowired WebApplicationContext context) throws Exception {
        UUID base = qaLibrary();
        UUID id = indexSample();
        var client = new QaToolClient(context, issuer, "lead", boundThread("lead", base), 2);
        client.issue(200);
        var facts = client.read("/latest?limit=1", 200);
        assertThat(facts.has("asOf")).isTrue();
        assertThat(facts.at("/feedback/0/summary").asString()).isEqualTo("确认后的保费说明");
        assertThat(facts.toString()).doesNotContain("customerRef", "rawMessage", "私有草稿内容");
        assertThat(client.read("/scope", 200).get("feedback").size()).isZero();
        String evidence = "/feedback/" + id + "/revisions/";
        client.read(evidence + 1, 404);
        assertThat(report(queue.claim())).isTrue();
        ready(lead, 1);
        var scope = client.read("/scope", 200);
        assertThat(scope.get("scopeCode").asString()).isEqualTo("A1");
        assertThat(scope.at("/feedback/0/id").asString()).isEqualTo(id.toString());
        assertThat(scope.at("/feedback/0/version").asInt()).isOne();
        assertThat(scope.toString()).doesNotContain("summary", "rawMessage");
        assertThat(client.read("/scope?afterFeedback=" + id, 200).get("feedback").size()).isZero();
        assertThat(client.read(evidence + 1, 200)).isEqualTo(facts.at("/feedback/0"));
        published.confirm(issuer, "a", id, 1, false, UUID.randomUUID(), confirm("更正后"));
        client.read(evidence + 1, 404);
        client.read(evidence + 2, 404);
        var latest = client.read("/latest", 200);
        assertThat(latest.get("feedback").size()).isOne();
        assertThat(latest.at("/feedback/0/revision").asInt()).isEqualTo(2);
        assertThat(latest.at("/feedback/0/summary").asString()).isEqualTo("更正后");
        sql.execute("DELETE FROM scope_grant WHERE tenant_id=? AND membership_id=?", tenant, lead);
        client.read("/latest", 409);
        client.read(evidence + 1, 409);
    }

    @Test
    void qaLatestRespectsManagerAclPrivateDraftsAndDisabledAccounts(
            @Autowired WebApplicationContext context) throws Exception {
        UUID base = qaLibrary();
        var first = drafts.save(issuer, "a", UUID.randomUUID(), input("草稿 A")).draftId();
        var second = drafts.save(issuer, "b", UUID.randomUUID(), input("草稿 B")).draftId();
        var sales = new QaToolClient(context, issuer, "a", boundThread("a", base), 2);
        var manager = new QaToolClient(context, issuer, "lead", boundThread("lead", base), 2);
        sales.issue(200);
        manager.issue(200);
        assertThat(manager.read("/latest", 200).get("feedback").size()).isZero();
        published.confirm(issuer, "a", first, 1, true, UUID.randomUUID(), confirm("第一份"));
        published.confirm(issuer, "b", second, 1, true, UUID.randomUUID(), confirm("第二份"));
        var mine = sales.read("/latest", 200).get("feedback");
        assertThat(mine.size()).isOne();
        assertThat(mine.get(0).get("id").asString()).isEqualTo(first.toString());
        assertThat(manager.read("/latest", 200).get("feedback").size()).isEqualTo(2);
        assertThat(manager.read("/latest?limit=1", 200).at("/feedback/0/id").asString()).isEqualTo(second.toString());
        sql.execute("UPDATE account SET enabled=false WHERE tenant_id=? AND id=?", tenant, b);
        assertThat(manager.read("/latest", 200).get("feedback").size()).isOne();
        sql.execute("DELETE FROM knowledge_member WHERE tenant_id=? AND membership_id=?", tenant, a);
        sales.read("/latest", 409);
        sql.execute("UPDATE account SET enabled=false WHERE tenant_id=? AND id=?", tenant, lead);
        manager.read("/scope", 404);
    }

    @Test
    void qaSessionsAndSnapshotsStayPrivateEvenForDirectManagers() {
        var base = qaLibrary();
        var thread = qa.create(issuer, "a", UUID.randomUUID(), new QaService.NewThread("Private"));
        assertThat(thread.baseIds()).isEmpty();
        assertThat(thread.scope().scopeCode()).isEqualTo("A0");
        assertThat(qa.scope(issuer, "lead").scopeCode()).isEqualTo("A1");
        assertThat(qa.scope(issuer, "lead").libraries()).extracting(QaService.QaLibrary::id).containsExactly(base);
        assertThat(qa.scope(issuer, "admin").scopeCode()).isNull();
        for (String actor : List.of("b", "lead", "admin")) {
            assertThat(qa.list(issuer, actor, null)).isEmpty();
            assertThat(sql.fetch("SELECT * FROM qa_snapshot")).isEmpty();
            assertThatThrownBy(() -> qa.get(issuer, actor, thread.id()))
                    .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        }
        AccountService.bind(sql, UUID.randomUUID(), a);
        assertThat(sql.fetch("SELECT * FROM qa_thread")).isEmpty();
        AccountService.bind(sql, tenant, a);
        assertThat(sql.execute("UPDATE qa_snapshot SET base_id = ?", base)).isZero();
        assertThat(sql.execute("DELETE FROM qa_thread")).isZero();
        sql.execute("UPDATE account SET enabled=false WHERE tenant_id=? AND id=?", tenant, a);
        assertThat(sql.fetch("SELECT * FROM qa_thread")).isEmpty();
    }

    @Test
    void qaReauthorizesAfterRevocationAndNeverInheritsAnExpiredSelection() {
        UUID base = qaLibrary();
        var thread = qa.create(issuer, "a", UUID.randomUUID(), new QaService.NewThread("One"));
        qa.bind(issuer, "a", thread.id(), UUID.randomUUID(), new QaService.Bindings(1, List.of(base)));
        var next = qa.create(issuer, "a", UUID.randomUUID(), new QaService.NewThread("Two"));
        assertThat(next.baseIds()).containsExactly(base);
        qa.bind(issuer, "a", next.id(), UUID.randomUUID(), new QaService.Bindings(1, List.of()));
        assertThat(qa.get(issuer, "a", next.id()).baseIds()).isEmpty();
        assertThat(qa.get(issuer, "a", thread.id()).baseIds()).containsExactly(base);
        assertThat(qa.list(issuer, "a", next.id())).extracting(QaService.QaSummary::id).containsExactly(thread.id());
        sql.execute("DELETE FROM scope_grant WHERE tenant_id=? AND membership_id=?", tenant, a);
        assertThat(qa.get(issuer, "a", thread.id()).scope().scopeCode()).isNull();
        assertThat(qa.get(issuer, "a", thread.id()).scopeChanged()).isTrue();
        sql.execute("DELETE FROM knowledge_member WHERE tenant_id=? AND membership_id=?", tenant, a);
        var revoked = qa.get(issuer, "a", thread.id());
        assertThat(revoked.baseIds()).isEmpty();
        assertThat(revoked.scope().libraries()).isEmpty();
        assertThat(revoked.scopeChanged()).isTrue();
        assertThat(qa.create(issuer, "a", UUID.randomUUID(), new QaService.NewThread("Three")).baseIds()).isEmpty();
        assertThatThrownBy(() -> qa.bind(issuer, "a", thread.id(), UUID.randomUUID(),
                new QaService.Bindings(2, List.of(base)))).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
    }

    @Test
    void qaExpiredMembershipHidesTheLibraryOnReplayAndOnNewThreads() {
        UUID base = qaLibrary();
        UUID key = UUID.randomUUID();
        var input = new QaService.NewThread("Private");
        var thread = qa.create(issuer, "a", key, input);
        qa.bind(issuer, "a", thread.id(), UUID.randomUUID(), new QaService.Bindings(1, List.of(base)));
        sql.execute("""
                UPDATE knowledge_member SET valid_from=statement_timestamp()-interval '2 hours',
                    valid_until=statement_timestamp()-interval '1 hour' WHERE tenant_id=? AND membership_id=?
                """, tenant, a);
        var replay = qa.create(issuer, "a", key, input);
        assertThat(replay.id()).isEqualTo(thread.id());
        assertThat(replay.scopeChanged()).isTrue();
        assertThat(replay.baseIds()).isEmpty();
        var fresh = qa.create(issuer, "a", UUID.randomUUID(), input);
        assertThat(fresh.scopeChanged()).isFalse();
        assertThat(fresh.baseIds()).isEmpty();
        assertThatThrownBy(() -> sql.execute("""
                INSERT INTO qa_snapshot (tenant_id,membership_id,thread_id,version_no,request_id,base_id,scope_code)
                VALUES (?,?,?,3,gen_random_uuid(),?,'A0')
                """, tenant, a, thread.id(), base)).isInstanceOf(DataAccessException.class);
    }

    @Test
    void qaHttpRejectsOverpostingStaleEditsAndForeignBindings(
            @Autowired WebApplicationContext context, @Autowired FilterChainProxy filters,
            @Autowired ObjectMapper mapper) throws Exception {
        UUID base = qaLibrary();
        var mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(filters).build();
        for (String user : List.of("a", "lead", "b")) when(decoder.decode(user)).thenReturn(token(user));
        String path = "/api/v1/qa/threads";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/me/scope").header("Authorization", "Bearer a")).andExpect(status().isOk());
        String key = UUID.randomUUID().toString();
        for (String body : List.of("{\"title\":\" \"}", "{\"title\":\"Hi\",\"scopeCode\":\"A1\"}")) {
            mvc.perform(post(path).header("Authorization", "Bearer a").header("Idempotency-Key", key)
                    .contentType("application/json").content(body)).andExpect(status().isBadRequest());
        }
        var create = post(path).header("Authorization", "Bearer a").header("Idempotency-Key", key)
                .contentType("application/json").content("{\"title\":\"Hi\"}");
        var response = mvc.perform(create).andExpect(status().isOk()).andReturn().getResponse();
        UUID id = mapper.readValue(response.getContentAsByteArray(), QaService.QaThread.class).id();
        mvc.perform(create).andExpect(status().isOk());
        assertThat(qa.list(issuer, "a", null)).hasSize(1);
        String bind = path + "/" + id + "/bindings";
        String body = "{\"baseVersion\":1,\"baseIds\":[\"" + base + "\"]}";
        mvc.perform(put(bind).header("Authorization", "Bearer lead").header("Idempotency-Key", key)
                .contentType("application/json").content(body)).andExpect(status().isNotFound());
        mvc.perform(put(bind).header("Authorization", "Bearer a").header("Idempotency-Key", UUID.randomUUID())
                .contentType("application/json").content(body.replace(base.toString(), UUID.randomUUID().toString())))
                .andExpect(status().isForbidden());
        var edit = put(bind).header("Authorization", "Bearer a").header("Idempotency-Key", UUID.randomUUID())
                .contentType("application/json").content(body);
        mvc.perform(edit).andExpect(status().isOk());
        mvc.perform(edit).andExpect(status().isOk());
        mvc.perform(put(bind).header("Authorization", "Bearer a").header("Idempotency-Key", UUID.randomUUID())
                .contentType("application/json").content(body)).andExpect(status().isConflict());
        assertThat(qa.get(issuer, "a", id).version()).isEqualTo(2);
        assertThat(sql.fetch("SELECT * FROM qa_snapshot")).hasSize(2);
    }

    private List<UUID> visible(UUID actor) {
        AccountService.bind(sql, tenant, actor);
        return sql.fetch("SELECT id FROM access_record").getValues(0, UUID.class);
    }

    private void acl(UUID actor, String effect) {
        sql.execute("INSERT INTO acl_binding (tenant_id, record_id, account_id, effect) VALUES (?, ?, ?, ?)",
                tenant, a, actor, effect);
    }

    @Test
    void rawSqlEnforcesTenantOwnerAndDirectManager() {
        assertThat(sql.fetch("SELECT * FROM access_record")).isEmpty();
        assertThat(visible(a)).containsExactly(a);
        assertThat(visible(b)).containsExactly(b);
        assertThat(visible(lead)).containsExactlyInAnyOrder(a, b);
        assertThat(visible(admin)).isEmpty();
        AccountService.bind(sql, UUID.randomUUID(), lead);
        assertThat(sql.fetch("SELECT * FROM access_record")).isEmpty();
    }

    @Test
    void shareIsObjectSpecificAndDenyWinsEvenForOwnerAndManager() {
        acl(b, "allow");
        acl(admin, "allow");
        assertThat(visible(b)).containsExactlyInAnyOrder(a, b);
        assertThat(visible(admin)).isEmpty();
        acl(b, "deny");
        acl(a, "deny");
        acl(lead, "deny");
        assertThat(visible(b)).containsExactly(b);
        assertThat(visible(a)).isEmpty();
        assertThat(visible(lead)).containsExactly(b);
    }

    @Test
    void ignoresExpiredAndFutureGrants() {
        sql.execute("""
                INSERT INTO acl_binding (tenant_id, record_id, account_id, effect, valid_from, valid_until)
                VALUES (?, ?, ?, 'allow', now() - interval '1 day', now()),
                       (?, ?, ?, 'deny', now() + interval '1 day', null)
                """, tenant, a, b, tenant, a, a);
        assertThat(visible(b)).containsExactly(b);
        assertThat(visible(a)).containsExactly(a);
    }

    @Test
    void rechecksCurrentRoleAndAccountBeforeReading() {
        assertThat(service.list(issuer, "lead")).hasSize(2);
        sql.execute("UPDATE account SET enabled = false WHERE tenant_id = ? AND id = ?", tenant, a);
        assertThat(visible(lead)).containsExactly(b);
        sql.execute("DELETE FROM role_action WHERE tenant_id = ? AND action_code = 'followup.read'", tenant);
        assertThat(visible(lead)).isEmpty();
    }

    private DraftInput input(String message) {
        return new DraftInput(null, null, null, DraftService.Product.CI, message, "下周回访");
    }

    @Test
    void draftIsPrivateEvenForManagerAndInvisibleAfterRevocation() {
        var draft = drafts.save(issuer, "a", UUID.randomUUID(), input("仅本人"));
        assertThat(drafts.detail(issuer, "a", draft.draftId())).isEqualTo(draft);
        assertThat(service.list(issuer, "lead")).hasSize(2);
        for (String user : List.of("b", "lead")) {
            assertThat(drafts.list(issuer, user).recent()).isEmpty();
            assertThatThrownBy(() -> drafts.detail(issuer, user, draft.draftId()))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
            assertThat(sql.fetch("SELECT * FROM feedback_draft")).isEmpty();
        }
        assertThatThrownBy(() -> drafts.list(issuer, "admin")).isInstanceOf(ResponseStatusException.class);
        AccountService.bind(sql, UUID.randomUUID(), a);
        assertThat(sql.fetch("SELECT * FROM feedback_draft")).isEmpty();
        AccountService.bind(sql, tenant, a);
        sql.execute("DELETE FROM role_action WHERE tenant_id = ? AND action_code = 'followup.create'", tenant);
        assertThat(sql.fetch("SELECT * FROM feedback_draft")).isEmpty();
        assertThatThrownBy(() -> drafts.list(issuer, "a")).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void retriesSurviveRedisEvictionAndAreScopedToMembership() {
        UUID key = UUID.randomUUID();
        var first = drafts.save(issuer, "a", key, input("第一行\n第二行 "));
        String marker = "insurepulse:draft:" + tenant + ":" + a + ":" + key;
        assertThat(redis.getExpire(marker)).isBetween(1L, 600L);
        assertThat(drafts.save(issuer, "a", key, input(first.rawMessage()))).isEqualTo(first);
        redis.delete(marker);
        assertThat(drafts.save(issuer, "a", key, input(first.rawMessage()))).isEqualTo(first);
        assertThatThrownBy(() -> drafts.save(issuer, "a", key, input("不同内容")))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThat(drafts.save(issuer, "b", key, input("另一个人")).draftId()).isNotEqualTo(first.draftId());
        assertThat(drafts.list(issuer, "a").recent()).hasSize(1);
    }

    @Test
    void publicationRoutesBindTheCallerAndConsumeOnlyTheirSuggestion(
            @Autowired WebApplicationContext context, @Autowired FilterChainProxy filters,
            @Autowired ObjectMapper mapper) throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(filters).build();
        for (String name : List.of("a", "b", "lead", "admin")) {
            when(decoder.decode(name)).thenReturn(token(name));
        }
        var draft = drafts.save(issuer, "a", UUID.randomUUID(), input("客户同意下周回访"));
        var source = drafts.trace(issuer, "a", draft, new SuggestionClient.FeedbackSuggestion(
                null, null, null, "初始建议", null, null, null, SuggestionClient.Provider.model,
                "test-model", "test-rules", java.util.Set.of(), null));
        var publish = "/api/v1/feedback/drafts/" + draft.draftId() + "/versions/1/publish";
        var history = "/api/v1/feedback/" + draft.draftId() + "/revisions";
        String key = UUID.randomUUID().toString();
        String body = """
                {"confirmed":true,"summary":"本人核对后的摘要","intentLevel":"B",
                 "suggestedNextAction":"周五回访","nextActionDueAt":"2027-01-29T14:00:00+08:00",
                 "suggestionId":"%s"}
                """.formatted(source.suggestionId());
        mvc.perform(post(publish)).andExpect(status().isUnauthorized());
        mvc.perform(post(publish).header("Authorization", "Bearer b").header("Idempotency-Key", key)
                .contentType("application/json").content(body)).andExpect(status().isNotFound());
        mvc.perform(post(publish).header("Authorization", "Bearer a").header("Idempotency-Key", key)
                .contentType("application/json").content(body.replace("true", "false")))
                .andExpect(status().isBadRequest());
        mvc.perform(post(publish).header("Authorization", "Bearer a").header("Idempotency-Key", key)
                .contentType("application/json").content(body.replace("{", "{\"rawMessage\":\"伪造\",")))
                .andExpect(status().isBadRequest());
        for (int i = 0; i < 2; i++) {
            var response = mvc.perform(post(publish).header("Authorization", "Bearer a").header("Idempotency-Key", key)
                    .contentType("application/json").content(body)).andExpect(status().isOk()).andReturn().getResponse();
            var json = mapper.readTree(response.getContentAsByteArray());
            assertThat(json.get("revision").asInt()).isOne();
            assertThat(json.get("rawMessage").asString()).isEqualTo(draft.rawMessage());
            assertThat(json.get("summary").asString()).isEqualTo("本人核对后的摘要");
            assertThat(json.get("intentLevel").asString()).isEqualTo("B");
        }
        mvc.perform(post(history + "/1/revise").header("Authorization", "Bearer a")
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType("application/json")
                .content("{\"confirmed\":true,\"summary\":\"再次更正\"}")).andExpect(status().isOk());
        var response = mvc.perform(get(history).header("Authorization", "Bearer lead"))
                .andExpect(status().isOk()).andReturn().getResponse();
        var items = mapper.readTree(response.getContentAsByteArray());
        assertThat(items.size()).isEqualTo(2);
        assertThat(items.get(0).get("canRevise").asBoolean()).isFalse();
        for (String name : List.of("b", "admin")) {
            mvc.perform(get(history).header("Authorization", "Bearer " + name)).andExpect(status().isNotFound());
        }
        AccountService.bind(sql, tenant, a);
        assertThat(sql.fetch("SELECT suggestion_id FROM feedback_revision").getValues(0, UUID.class))
                .containsExactly(source.suggestionId(), source.suggestionId());
        assertThat(sql.fetchCount(sql.selectFrom("feedback_outbox"))).isEqualTo(2);
    }

    @Autowired FeedbackIndexQueue queue;

    private UUID indexSample() {
        // Isolate the test poller from real events even on a populated development DB.
        // This policy rolls back with the fixture.
        sql.execute("CREATE POLICY test_queue ON feedback_outbox AS RESTRICTIVE USING (tenant_id='" + tenant + "')");
        UUID id = drafts.save(issuer, "a", UUID.randomUUID(), input("私有草稿内容")).draftId();
        assertThat(queue.claim()).isNull();
        published.confirm(issuer, "a", id, 1, true, UUID.randomUUID(), confirm("确认后的保费说明"));
        return id;
    }

    private boolean report(FeedbackIndexQueue.Job job) {
        String key = job.tenant() + ":" + job.feedback() + ":" + job.revision();
        return queue.finish(job.lease(), key, job.model(), job.purge());
    }

    private void ready(UUID user, Integer... revisions) {
        sql.fetchOne("SELECT set_config('insurepulse.feedback_dispatch','off',true)");
        AccountService.bind(sql, tenant, user);
        assertThat(sql.fetch("SELECT revision_no FROM feedback_index_ready").getValues(0, Integer.class))
                .containsExactly(revisions);
    }

    @Test
    void workerRoutesRequireSecretAndBindCompletionToTheExactVersion(
            @Autowired WebApplicationContext context, @Autowired FilterChainProxy filters,
            @Autowired ObjectMapper mapper,
            @org.springframework.beans.factory.annotation.Value("${INGEST_WORKER_PASSWORD}") String secret) throws Exception {
        UUID id = indexSample();
        var mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(filters).build();
        String root = "/internal/v1/ingest/feedback/";
        mvc.perform(post(root + "claim")).andExpect(status().isForbidden());
        var response = mvc.perform(post(root + "claim").header("X-Worker-Key", secret))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        var job = mapper.readValue(response.getContentAsByteArray(), FeedbackIndexQueue.Job.class);
        assertThat(job.feedback()).isEqualTo(id);
        assertThat(job.summary()).isEqualTo("确认后的保费说明");
        assertThat(job.purge()).isFalse();
        assertThat(queue.claim()).isNull();
        String path = root + job.lease() + "/result";
        var fixture = mapper.readTree(Files.readString(Path.of("../../contracts/feedback-index.json")));
        var expected = fixture.get("job");
        String reference = fixture.toString()
                .replace(expected.get("tenant").asString(), tenant.toString())
                .replace(expected.get("feedback").asString(), id.toString())
                .replace(expected.get("lease").asString(), job.lease().toString());
        var contract = mapper.readTree(reference);
        assertThat(mapper.readTree(response.getContentAsByteArray())).isEqualTo(contract.get("job"));
        String result = contract.get("result").toString();
        mvc.perform(post(path).header("X-Worker-Key", secret).contentType("application/json")
                .content(result.replace(":1\"", ":2\""))).andExpect(status().isConflict());
        ready(a);
        mvc.perform(post(path).header("X-Worker-Key", secret).contentType("application/json")
                .content(result)).andExpect(status().isNoContent());
        assertThat(report(job)).isFalse();
        ready(a, 1);
        ready(b);
        ready(lead, 1);
        sql.execute("DELETE FROM scope_grant WHERE tenant_id=? AND membership_id=?", tenant, lead);
        ready(lead);
        assertThat(sql.execute("UPDATE feedback_outbox SET state='PENDING'")).isZero();
    }

    @Test
    void revisionImmediatelyHidesOldHitsAndPurgeCannotDeleteTheNewVersion() {
        UUID id = indexSample();
        assertThat(report(queue.claim())).isTrue();
        ready(lead, 1);
        published.confirm(issuer, "a", id, 1, false, UUID.randomUUID(), confirm("已更正"));
        ready(lead);
        var purge = queue.claim();
        assertThat(purge.purge()).isTrue();
        assertThat(purge.summary()).isNull();
        assertThat(purge.revision()).isOne();
        var latest = queue.claim();
        assertThat(latest.revision()).isEqualTo(2);
        assertThat(latest.summary()).isEqualTo("已更正");
        assertThat(report(latest)).isTrue();
        assertThat(report(purge)).isTrue();
        ready(lead, 2);
        assertThat(queue.claim()).isNull();
    }

    @Test
    void changedOrRevokedDuringIndexingCannotBecomeReady() {
        UUID id = indexSample();
        var old = queue.claim();
        published.confirm(issuer, "a", id, 1, false, UUID.randomUUID(), confirm("修订版"));
        assertThat(report(old)).isFalse();
        var latest = queue.claim();
        assertThat(latest.revision()).isEqualTo(2);
        sql.execute("UPDATE account SET enabled=false WHERE tenant_id=? AND id=?", tenant, a);
        assertThat(report(latest)).isFalse();
        for (int i = 0; i < 2; i++) {
            var purge = queue.claim();
            assertThat(purge.purge()).isTrue();
            assertThat(purge.summary()).isNull();
            assertThat(report(purge)).isTrue();
        }
        ready(lead);
    }

    @Test
    void recoversAbandonedLeasesAndCleansUpAfterBoundedRetries() {
        indexSample();
        var abandoned = queue.claim();
        sql.execute("UPDATE feedback_outbox SET lease_until=statement_timestamp() WHERE lease_id=?", abandoned.lease());
        for (int attempt = 2; attempt <= 5; attempt++) {
            var job = queue.claim();
            assertThat(job.purge()).isFalse();
            assertThat(job.lease()).isNotEqualTo(abandoned.lease());
            assertThat(report(abandoned)).isFalse();
            assertThat(queue.retry(job.lease())).isTrue();
            assertThat(queue.claim()).isNull();
            sql.execute("UPDATE feedback_outbox SET available_at=statement_timestamp() WHERE tenant_id=?", tenant);
        }
        var purge = queue.claim();
        assertThat(purge.purge()).isTrue();
        assertThat(report(purge)).isTrue();
        assertThat(queue.claim()).isNull();
        assertThat(sql.fetchValue("SELECT state FROM feedback_outbox WHERE tenant_id=?", tenant)).isEqualTo("FAILED");
        ready(a);
        assertThat(published.recent(issuer, "lead").get(0).indexState()).isEqualTo(IndexState.FAILED);
        assertThat(published.indexed(issuer, "a", null)).isEmpty();
    }

    @Test
    void supersededPendingJobAndRevokedOwnerNeverReleaseText() {
        UUID id = indexSample();
        published.confirm(issuer, "a", id, 1, false, UUID.randomUUID(), confirm("新版本"));
        var old = queue.claim();
        assertThat(old.purge()).isTrue();
        assertThat(old.summary()).isNull();
        assertThat(queue.retry(old.lease())).isTrue();
        sql.execute("UPDATE account SET enabled=false WHERE tenant_id=? AND id=?", tenant, a);
        var latest = queue.claim();
        assertThat(latest.purge()).isTrue();
        assertThat(latest.nextAction()).isNull();
        assertThat(report(latest)).isTrue();
        sql.execute("UPDATE feedback_outbox SET available_at=statement_timestamp() WHERE tenant_id=?", tenant);
        assertThat(report(queue.claim())).isTrue();
        assertThat(queue.claim()).isNull();
        ready(lead);
    }

    @Test
    void statusIsScopedAndFailureDoesNotErasePublishedFeedback() {
        UUID id = indexSample();
        ready(lead);
        assertThat(published.recent(issuer, "lead").get(0).indexState()).isEqualTo(IndexState.PENDING);
        var job = queue.claim();
        ready(lead);
        assertThat(sql.fetch("SELECT * FROM feedback_outbox")).isEmpty();
        assertThat(published.recent(issuer, "lead").get(0).indexState()).isEqualTo(IndexState.INDEXING);
        assertThat(queue.retry(job.lease())).isTrue();
        ready(lead);
        assertThat(published.recent(issuer, "lead").get(0).indexState()).isEqualTo(IndexState.RETRYING);
        assertThat(published.indexed(issuer, "a", null)).isEmpty();
        assertThatThrownBy(() -> published.evidence(issuer, "a", id, 1)).isInstanceOf(ResponseStatusException.class);
        assertThat(published.recent(issuer, "b")).isEmpty();
    }

    @Test
    void evidenceIsRecheckedAfterARevisionOrAnAclChange() {
        UUID id = indexSample();
        assertThat(report(queue.claim())).isTrue();
        ready(lead, 1);
        assertThat(published.indexed(issuer, "lead", null)).containsExactly(new FeedbackService.FeedbackRef(id, 1));
        assertThat(published.indexed(issuer, "lead", id)).isEmpty();
        assertThat(published.indexed(issuer, "b", null)).isEmpty();
        assertThat(published.indexed(issuer, "admin", null)).isEmpty();
        var hit = published.evidence(issuer, "lead", id, 1);
        assertThat(hit.indexState()).isEqualTo(IndexState.READY);
        assertThat(hit.indexedAt()).isAfterOrEqualTo(hit.confirmedAt());
        assertThatThrownBy(() -> published.evidence(issuer, "b", id, 1)).isInstanceOf(ResponseStatusException.class);
        sql.execute("DELETE FROM scope_grant WHERE tenant_id=? AND membership_id=?", tenant, lead);
        assertThatThrownBy(() -> published.evidence(issuer, "lead", id, 1)).isInstanceOf(ResponseStatusException.class);
        published.confirm(issuer, "a", id, 1, false, UUID.randomUUID(), confirm("更正后的说明"));
        assertThat(published.indexed(issuer, "a", null)).isEmpty();
        assertThatThrownBy(() -> published.evidence(issuer, "a", id, 1)).isInstanceOf(ResponseStatusException.class);
        assertThat(published.history(issuer, "a", id)).extracting(FeedbackService.PublishedFeedback::indexState)
                .containsExactly(IndexState.PENDING, IndexState.SUPERSEDED);
    }

    private Confirmation confirm(String summary) {
        return new Confirmation(true, summary, SuggestionClient.Stage.SOLUTION, SuggestionClient.Intent.B,
                SuggestionClient.Objection.PRICE, "电话回访", java.time.OffsetDateTime.parse("2027-01-29T15:00:00+08:00"), null);
    }

    @Test
    void onlyPublishedFeedbackFlowsToTheDirectManagerAndRevocationIsLive() {
        var id = drafts.save(issuer, "a", UUID.randomUUID(), input("原文\n保留换行")).draftId();
        assertThat(published.recent(issuer, "lead")).isEmpty();
        var first = published.confirm(issuer, "a", id, 1, true, UUID.randomUUID(), confirm("已核对"));
        assertThat(first.canRevise()).isTrue();
        assertThat(first.rawMessage()).isEqualTo("原文\n保留换行");
        assertThat(drafts.list(issuer, "a").recent()).isEmpty();
        assertThat(published.recent(issuer, "lead")).singleElement().satisfies(item -> {
            assertThat(item.summary()).isEqualTo("已核对");
            assertThat(item.canRevise()).isFalse();
        });
        for (String user : List.of("b", "peer", "admin")) {
            assertThat(published.recent(issuer, user)).isEmpty();
            assertThat(sql.fetch("SELECT * FROM feedback_revision")).isEmpty();
            assertThatThrownBy(() -> published.history(issuer, user, id)).isInstanceOf(ResponseStatusException.class);
        }
        AccountService.bind(sql, tenant, lead);
        sql.execute("DELETE FROM scope_grant WHERE tenant_id=? AND membership_id=?", tenant, lead);
        assertThat(sql.fetch("SELECT * FROM feedback")).isEmpty();
        AccountService.bind(sql, UUID.randomUUID(), a);
        assertThat(sql.fetch("SELECT * FROM feedback_revision")).isEmpty();
    }

    @Test
    void repeatedCommandsReturnTheOriginalRevisionAndOnlyOneEventPerVersion() {
        UUID id = drafts.save(issuer, "a", UUID.randomUUID(), input("客户反馈")).draftId();
        UUID key = UUID.randomUUID(), edit = UUID.randomUUID();
        var first = published.confirm(issuer, "a", id, 1, true, key, confirm("初版"));
        var second = published.confirm(issuer, "a", id, 1, false, edit, confirm("更正"));
        assertThat(published.confirm(issuer, "a", id, 1, true, key, confirm("初版"))).isEqualTo(first);
        assertThat(published.confirm(issuer, "a", id, 1, false, edit, confirm("更正"))).isEqualTo(second);
        var versions = published.history(issuer, "a", id);
        assertThat(versions).hasSize(2);
        assertThat(versions.get(0)).isEqualTo(second);
        assertThat(versions.get(1).indexState()).isEqualTo(IndexState.SUPERSEDED);
        assertThat(versions.get(1)).usingRecursiveComparison().ignoringFields("indexState").isEqualTo(first);
        assertThat(published.recent(issuer, "a")).containsExactly(second);
        assertThat(sql.fetch("SELECT action FROM feedback_audit ORDER BY revision_no").getValues(0, String.class))
                .containsExactly("PUBLISH", "REVISE");
        assertThat(sql.fetch("SELECT state FROM feedback_outbox").getValues(0, String.class)).containsExactly("PENDING", "PENDING");
        assertThat(sql.execute("UPDATE feedback_revision SET summary='覆盖'")).isZero();
        assertThat(sql.execute("DELETE FROM feedback")).isZero();
        assertThatThrownBy(() -> published.confirm(issuer, "a", id, 1, true, key, confirm("篡改")))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> published.confirm(issuer, "a", id, 1, false, UUID.randomUUID(), confirm("过期")))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> published.confirm(issuer, "a", id, 1, true, UUID.randomUUID(), confirm("重复")))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> drafts.save(issuer, "a", UUID.randomUUID(),
                new DraftInput(id, 1, null, null, "重新打开", null))).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> drafts.detail(issuer, "a", id)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void rejectsUnconfirmedSensitiveStaleOrForeignInput() {
        UUID id = drafts.save(issuer, "a", UUID.randomUUID(), input("记录")).draftId();
        drafts.save(issuer, "a", UUID.randomUUID(), new DraftInput(id, 1, null, null, "第二版", null));
        for (var bad : List.of(new Confirmation(false, "未确认", null, null, null, null, null, null),
                confirm(" "), confirm("13800001111"), confirm("字".repeat(2001)),
                new Confirmation(true, "无行动", null, null, null, null, java.time.OffsetDateTime.now(), null),
                new Confirmation(true, "伪造建议", null, null, null, null, null, UUID.randomUUID()))) {
            assertThatThrownBy(() -> published.confirm(issuer, "a", id, 2, true, UUID.randomUUID(), bad))
                    .isInstanceOf(ResponseStatusException.class);
        }
        assertThatThrownBy(() -> published.confirm(issuer, "a", id, 1, true, UUID.randomUUID(), confirm("旧版")))
                .isInstanceOf(ResponseStatusException.class);
        for (String user : List.of("b", "lead", "admin")) {
            assertThatThrownBy(() -> published.confirm(issuer, user, id, 2, true, UUID.randomUUID(), confirm("代发")))
                    .isInstanceOf(ResponseStatusException.class);
        }
        assertThat(published.recent(issuer, "a")).isEmpty();
        assertThat(sql.fetch("SELECT * FROM feedback_outbox")).isEmpty();
        published.confirm(issuer, "a", id, 2, true, UUID.randomUUID(), confirm("发布"));
        assertThatThrownBy(() -> published.confirm(issuer, "lead", id, 1, false, UUID.randomUUID(), confirm("代改")))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void failedOutboxInsertRollsBackPublicationAndLeavesDraftOpen() {
        UUID id = drafts.save(issuer, "a", UUID.randomUUID(), input("回滚测试")).draftId();
        sql.execute("SAVEPOINT before_publish");
        // Scoped to this rollback-only fixture. Reject only the event for this synthetic tenant.
        sql.execute("ALTER TABLE feedback_outbox ADD CONSTRAINT fault_injection CHECK (tenant_id <> '"
                + tenant + "'::uuid) NOT VALID");
        assertThatThrownBy(() -> published.confirm(issuer, "a", id, 1, true, UUID.randomUUID(), confirm("回滚")))
                .isInstanceOfSatisfying(DataAccessException.class, e -> assertThat(e.sqlState()).isEqualTo("23514"));
        sql.execute("ROLLBACK TO SAVEPOINT before_publish");
        assertThat(drafts.detail(issuer, "a", id).version()).isOne();
        assertThat(sql.fetch("SELECT * FROM feedback_audit")).isEmpty();
        assertThat(sql.fetch("SELECT * FROM feedback_acl")).isEmpty();
        assertThat(published.recent(issuer, "a")).isEmpty();
    }

    private Jwt token(String user) {
        return Jwt.withTokenValue("test").header("alg", "test").issuer(issuer).subject(user).build();
    }

    @Test
    void suggestionsCheckOwnerAndRejectStaleVersionsBeforeCallingAi() {
        var draft = drafts.save(issuer, "a", UUID.randomUUID(), input("原文保持不变"));
        var ai = mock(SuggestionClient.class);
        var controller = new SuggestionController(drafts, ai);
        for (String user : List.of("b", "lead", "admin")) {
            assertThatThrownBy(() -> controller.suggest(token(user), draft.draftId(), 1))
                    .isInstanceOf(ResponseStatusException.class);
        }
        assertThatThrownBy(() -> controller.suggest(token("a"), draft.draftId(), 2))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        verifyNoInteractions(ai);
        var suggestion = new SuggestionClient.FeedbackSuggestion(null, null, null, "提取摘要", null, null,
                null, SuggestionClient.Provider.rules, null, "test-v1", java.util.Set.of(), null);
        when(ai.generate(draft)).thenReturn(suggestion);
        assertThat(controller.suggest(token("a"), draft.draftId(), 1).suggestionId()).isNotNull();
        assertThat(drafts.detail(issuer, "a", draft.draftId())).isEqualTo(draft);
        assertThat(sql.fetchCount(sql.selectFrom("feedback_draft"))).isOne();
    }

    @Test
    void dropsSuggestionIfDraftChangesOrAccessExpiresWhileWaiting() {
        var draft = drafts.save(issuer, "a", UUID.randomUUID(), input("原文"));
        var ai = mock(SuggestionClient.class);
        var controller = new SuggestionController(drafts, ai);
        when(ai.generate(any())).thenAnswer(invocation -> {
            drafts.save(issuer, "a", UUID.randomUUID(), new DraftInput(draft.draftId(), 1, null, null, "新版本", null));
            return null;
        }).thenAnswer(invocation -> {
            sql.execute("DELETE FROM role_action WHERE tenant_id = ? AND action_code = 'followup.create'", tenant);
            return null;
        });
        assertThatThrownBy(() -> controller.suggest(token("a"), draft.draftId(), 1))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThatThrownBy(() -> controller.suggest(token("a"), draft.draftId(), 2))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
    }

    @Test
    void draftCannotBeInsertedForAnotherMembership() {
        AccountService.bind(sql, tenant, b);
        assertThatThrownBy(() -> sql.execute("""
                INSERT INTO feedback_draft (tenant_id, membership_id, draft_id, version_no, request_id, raw_message)
                VALUES (?, ?, gen_random_uuid(), 1, gen_random_uuid(), '不可代写')
                """, tenant, a)).isInstanceOfSatisfying(DataAccessException.class,
                        error -> assertThat(error.sqlState()).isEqualTo("42501"));
    }

    @Test
    void staleEditCannotOverwriteAnImmutableVersion() {
        var first = drafts.save(issuer, "a", UUID.randomUUID(), input("原文"));
        var update = new DraftInput(first.draftId(), 1, null, null, "补充", null);
        UUID key = UUID.randomUUID();
        var edited = drafts.save(issuer, "a", key, update);
        assertThat(edited.version()).isEqualTo(2);
        assertThat(drafts.save(issuer, "a", key, update)).isEqualTo(edited);
        assertThatThrownBy(() -> drafts.save(issuer, "a", UUID.randomUUID(), update))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThat(drafts.list(issuer, "a").recent()).singleElement()
                .satisfies(d -> assertThat(d.preview()).isEqualTo("补充"));
        assertThat(sql.execute("UPDATE feedback_draft SET raw_message = '覆盖' WHERE draft_id = ?",
                first.draftId())).isZero();
        assertThat(sql.fetchValue("SELECT raw_message FROM feedback_draft WHERE version_no = 1")).isEqualTo("原文");
        assertThatThrownBy(() -> drafts.save(issuer, "b", UUID.randomUUID(), update))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
    }

    @Test
    void validatesDraftBoundariesAndRejectsUnassignedCustomer() {
        for (var body : List.of(input("　\n "), input("原".repeat(4001)), input("a\0b"),
                new DraftInput(null, null, "CUST-FFFF", null, "跟进", null),
                new DraftInput(null, null, null, null, "跟进", "a".repeat(501)),
                new DraftInput(null, 1, null, null, "跟进", null))) {
            assertThatThrownBy(() -> drafts.save(issuer, "a", UUID.randomUUID(), body))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        }
        String raw = "📅".repeat(4000);
        assertThat(drafts.save(issuer, "a", UUID.randomUUID(), input(raw)).rawMessage()).isEqualTo(raw);
    }

    @Test
    void noWritesOnBehalfOfAnotherAccount() {
        AccountService.bind(sql, tenant, a);
        assertThatThrownBy(() -> sql.execute("""
                INSERT INTO access_record (tenant_id, owner_membership_id, title, detail)
                VALUES (?, ?, 'Other', 'Other')
                """, tenant, b)).isInstanceOfSatisfying(DataAccessException.class,
                        error -> assertThat(error.sqlState()).isEqualTo("42501"));
    }

    @Test
    void contextDoesNotSurviveRollbackOnTheSameConnection() {
        sql.execute("SAVEPOINT before_identity");
        assertThat(service.detail(issuer, "a", a).detail()).isEqualTo("Private");
        sql.execute("ROLLBACK TO SAVEPOINT before_identity");
        assertThat(sql.fetch("SELECT * FROM access_record")).isEmpty();
    }
}
