package com.insurepulse.identity;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jooq.DSLContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Opt-in fixture for the local Keycloak realm. Never update existing identity bindings. */
@Component
@Profile("local-seed")
public class LocalAccountSeed implements ApplicationRunner {
    private static final String CODE = "insurepulse-local";
    private final DSLContext sql;
    private final String issuer;
    private final Map<String, UUID> subjects;

    record Directory(String issuer, Map<String, UUID> subjects) {}

    public LocalAccountSeed(DSLContext sql, ObjectMapper mapper,
                            @Value("${spring.datasource.url}") String database,
                            @Value("${insurepulse.oidc.issuer}") String issuer,
                            @Value("${INSUREPULSE_LOCAL_SUBJECTS}") String json) {
        var directory = mapper.readValue(json, Directory.class);
        this.sql = sql;
        this.issuer = issuer;
        this.subjects = directory.subjects();
        if (!database.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/insurepulse(?:_w4_[0-9a-f]{32})?")
                || !issuer.matches("http://127[.]0[.]0[.]1:[0-9]+/realms/insurepulse")
                || !issuer.equals(directory.issuer())
                || !subjects.keySet().equals(Set.of("sales-a", "sales-b", "lead-c", "admin-d"))
                || subjects.containsValue(null) || new HashSet<>(subjects.values()).size() != 4) {
            throw new IllegalArgumentException("Expected four distinct identities and local development services");
        }
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        seedDirectory();
        seedLibrary();
        example("sales-a", "517c09a8-b100-40a0-b001-000000000001", "家庭保障需求回访",
                "客户希望在周五下午沟通家庭保障需求，届时确认预算和保障对象。");
        example("sales-b", "517c09a8-b100-40a0-b001-000000000002", "续保资料确认",
                "客户已收到续保提醒，计划下周一核对联系地址和所需资料。");
    }

    private void example(String username, String id, String title, String detail) {
        var account = sql.fetchSingle("""
                SELECT a.tenant_id, a.id FROM account a JOIN organization o USING (tenant_id)
                WHERE o.code = ? AND a.issuer = ? AND a.subject = ?
                """, CODE, issuer, subjects.get(username).toString());
        AccountService.bind(sql, account.get("tenant_id", UUID.class), account.get("id", UUID.class));
        sql.execute("""
                INSERT INTO feedback_customer (tenant_id, membership_id, customer_ref)
                SELECT tenant_id, membership_id, ? FROM feedback_writer ON CONFLICT DO NOTHING
                """, username.equals("sales-a") ? "CUST-7F3A" : "CUST-9D2B");
        sql.execute("""
                INSERT INTO access_record (tenant_id, id, owner_membership_id, title, detail)
                SELECT tenant_id, ?, membership_id, ?, ? FROM current_reader
                ON CONFLICT (tenant_id, id) DO NOTHING
                """, UUID.fromString(id), title, detail);
    }

    private void seedLibrary() {
        var lead = sql.fetchSingle("""
                SELECT a.tenant_id, a.id, d.id AS dept FROM account a JOIN organization o USING (tenant_id)
                JOIN department d USING (tenant_id)
                WHERE o.code = ? AND d.code = 'sales' AND a.issuer = ? AND a.subject = ?
                """, CODE, issuer, subjects.get("lead-c").toString());
        UUID tenant = lead.get("tenant_id", UUID.class);
        UUID base = UUID.fromString("517c09a8-b100-40a0-b003-000000000001");
        // Do not undo local changes to actions or grants when the seed is run again.
        if (sql.fetchOptional("SELECT 1 FROM knowledge_member WHERE tenant_id = ? AND base_id = ? LIMIT 1",
                tenant, base).isPresent()) return;
        AccountService.bind(sql, tenant, lead.get("id", UUID.class));
        sql.execute("""
                INSERT INTO role_action VALUES (?, 'sales', 'knowledge.read'),
                    (?, 'team_lead', 'knowledge.read'), (?, 'team_lead', 'knowledge.upload'),
                    (?, 'team_lead', 'knowledge.download')
                ON CONFLICT DO NOTHING
                """, tenant, tenant, tenant, tenant);
        int created = sql.execute("""
                INSERT INTO knowledge_base (tenant_id, id, department_id, name)
                VALUES (?, ?, ?, '销售部知识库') ON CONFLICT DO NOTHING
                """, tenant, base, lead.get("dept", UUID.class));
        if (created == 0) return; // Never re-grant a revoked membership on restart.
        sql.execute("""
                INSERT INTO knowledge_member (tenant_id, base_id, membership_id, can_upload)
                SELECT a.tenant_id, ?, m.id, a.subject = ? FROM account a
                JOIN team_membership m ON m.tenant_id = a.tenant_id AND m.account_id = a.id
                WHERE a.tenant_id = ? AND a.issuer = ? AND a.subject IN (?, ?)
                  AND tstzrange(m.valid_from, m.valid_until, '[)') @> CURRENT_TIMESTAMP
                """, base, subjects.get("lead-c").toString(), tenant, issuer,
                subjects.get("lead-c").toString(), subjects.get("sales-a").toString());
    }

    private void seedDirectory() {
        UUID tenant = sql.fetchOptional("""
                INSERT INTO organization (code, name) VALUES (?, '保脉演示机构')
                ON CONFLICT (code) DO NOTHING RETURNING tenant_id
                """, CODE).map(row -> row.get(0, UUID.class)).orElse(null);
        if (tenant == null) {
            var bound = sql.fetch("""
                    SELECT a.subject FROM account a JOIN organization o USING (tenant_id)
                    WHERE o.code = ? AND a.issuer = ?
                    """, CODE, issuer).intoSet("subject", String.class);
            if (!subjects.values().stream().map(UUID::toString).allMatch(bound::contains)) {
                throw new IllegalStateException("Existing local bindings differ. Review the issuer and subjects.");
            }
            return;
        }
        UUID department = sql.fetchOne("""
                INSERT INTO department (tenant_id, code, name) VALUES (?, 'sales', '销售部') RETURNING id
                """, tenant).get(0, UUID.class);
        UUID team = sql.fetchOne("""
                INSERT INTO team (tenant_id, department_id, code, name)
                VALUES (?, ?, 'sales-1', '销售一组') RETURNING id
                """, tenant, department).get(0, UUID.class);

        role(tenant, "sales", "销售顾问", "followup.create", "followup.read");
        role(tenant, "team_lead", "团队主管", "followup.read", "team.summary");
        role(tenant, "system_admin", "系统管理员", "account.manage");
        Member lead = member(tenant, team, "lead-c", "主管 C", "team_lead", "A1", null);
        member(tenant, team, "sales-a", "销售 A", "sales", "A0", lead);
        member(tenant, team, "sales-b", "销售 B", "sales", "A0", lead);
        member(tenant, team, "admin-d", "管理员 D", "system_admin", null, null);
    }

    private void role(UUID tenant, String code, String name, String... actions) {
        sql.execute("INSERT INTO role_template (tenant_id, code, name) VALUES (?, ?, ?)", tenant, code, name);
        for (String action : actions) {
            sql.execute("INSERT INTO role_action (tenant_id, role_code, action_code) VALUES (?, ?, ?)",
                    tenant, code, action);
        }
    }

    private record Member(UUID account, UUID membership) {}

    private Member member(UUID tenant, UUID team, String username, String name, String role,
                          String scope, Member manager) {
        UUID account = sql.fetchOne("""
                INSERT INTO account (tenant_id, issuer, subject, display_name)
                VALUES (?, ?, ?, ?) RETURNING id
                """, tenant, issuer, subjects.get(username).toString(), name).get(0, UUID.class);
        UUID membership = sql.fetchOne("""
                INSERT INTO team_membership
                    (tenant_id, team_id, account_id, manager_membership_id, manager_account_id)
                VALUES (?, ?, ?, ?, ?) RETURNING id
                """, tenant, team, account, manager == null ? null : manager.membership(),
                manager == null ? null : manager.account()).get(0, UUID.class);
        sql.execute("INSERT INTO account_role (tenant_id, membership_id, role_code) VALUES (?, ?, ?)",
                tenant, membership, role);
        if (scope != null) {
            sql.execute("INSERT INTO scope_grant (tenant_id, membership_id, scope_code) VALUES (?, ?, ?)",
                    tenant, membership, scope);
        }
        return new Member(account, membership);
    }
}
