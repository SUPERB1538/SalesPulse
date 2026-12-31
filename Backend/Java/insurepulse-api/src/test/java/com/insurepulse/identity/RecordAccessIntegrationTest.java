package com.insurepulse.identity;

import java.util.List;
import java.util.UUID;

import com.insurepulse.feedback.DraftService;
import com.insurepulse.feedback.DraftService.DraftInput;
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
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "AI_PORT=1")
@EnabledIfEnvironmentVariable(named = "INSUREPULSE_INTEGRATION_TESTS", matches = "true")
@Transactional
class RecordAccessIntegrationTest {
    @Autowired DSLContext sql;
    @Autowired RecordAccessService service;
    @Autowired DraftService drafts;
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
        var suggestion = mock(SuggestionClient.FeedbackSuggestion.class);
        when(ai.generate(draft)).thenReturn(suggestion);
        assertThat(controller.suggest(token("a"), draft.draftId(), 1)).isSameAs(suggestion);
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
