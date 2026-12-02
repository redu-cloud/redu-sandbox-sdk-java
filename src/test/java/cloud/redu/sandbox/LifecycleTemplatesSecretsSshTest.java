package cloud.redu.sandbox;

import static cloud.redu.sandbox.FakeRedu.obj;
import static cloud.redu.sandbox.Support.client;
import static cloud.redu.sandbox.Support.envelope;
import static cloud.redu.sandbox.Support.fails;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cloud.redu.sandbox.FakeRedu.Injection;
import cloud.redu.sandbox.FakeRedu.Resp;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The routes of the API of 27 Nov 2026, against the fake: a sandbox's lifecycle (and idlePauseS at create and
 * fork), the account's limits, ended sandboxes, templates built from container images, secrets bound to hosts, SSH,
 * and the terminal over the platform's websocket. A port of redu-sandbox-sdk-ts
 * test/lifecycle-templates-secrets-ssh.test.ts, with the checks of this client's own types beside it.
 */
class LifecycleTemplatesSecretsSshTest {
    static final String U = "11111111-1111-4111-8111-111111111111";
    static final String KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl me@laptop";
    static final String SECRET_VALUE = "sk-test-0123456789-never-echoed";

    FakeRedu fake;
    Sandboxes sbx;

    @BeforeEach
    void start() throws Exception {
        fake = new FakeRedu();
        sbx = client(fake).sandboxes();
    }

    @AfterEach
    void stop() {
        fake.close();
    }

    JsonNode lastBody() {
        return fake.last().body();
    }

    static JsonNode json(String s) throws Exception {
        return FakeRedu.M.readTree(s);
    }

    String lastToken() {
        String[] t = new String[1];
        fake.edit(f -> t[0] = f.sessionTokens.get(f.sessionTokens.size() - 1));
        return t[0];
    }

    /** Everything an error shows: its message, its toString and its details. */
    static String shown(ReduException e) {
        return e.getMessage() + " " + e + " " + e.details();
    }

    // ---- sizes

    @Test
    void memorySizesStartAt1024() {
        assertEquals(List.of(1024, 2048, 4096, 8192), Sandboxes.SANDBOX_MEMORY_MB);
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").memoryMb(512)));
        assertEquals(400, e.status());
        assertEquals("validation_error", e.code());
        assertEquals("validation_error", fails(() -> sbx.resize(fake.addSandbox("proj-a", null).id,
                new ResizeInput().memoryMb(512))).code());
    }

    // ---- lifecycle

    @Test
    void getLifecycleShowsTheIdlePauseTheEndAndTheSpend() {
        FakeRedu.FSandbox s = fake.addSandbox("proj-a", x -> {
            x.idlePauseS = 300;
            x.spend = 0.2;
            x.maxSpend = 1.0;
        });
        SandboxLifecycle l = sbx.getLifecycle(s.id);
        assertEquals("/v1/sandboxes/" + s.id + "/lifecycle", fake.last().path());
        assertEquals(s.id, l.id());
        assertEquals(300, l.idlePauseS());
        assertTrue(l.idlePauseChangeable());
        assertEquals(0.2, l.spend(), 1e-12);
        assertEquals(1.0, l.maxSpend(), 1e-12);
        assertNull(l.keySpendCap());
        assertEquals(s.expiresAt.toString(), l.expiresAt());
        assertNotNull(l.maxExpiresAt());
    }

    @Test
    void getLifecycleReadsA202AgainAndAnotherAccountsIsNotFound() {
        String id = fake.addSandbox("proj-a", null).id;
        fake.edit(f -> f.pendingLifecycleRead = 1);
        assertEquals(id, sbx.getLifecycle(id).id());
        assertEquals(2, fake.requestsTo("GET", "/lifecycle$").size());
        String other = fake.addSandbox("proj-b", null).id;
        assertEquals("sandbox_not_found", fails(() -> sbx.getLifecycle(other)).code());
    }

    @Test
    void setLifecycleSendsOnlyTheFieldsGivenAndSaysWhatItChanged() throws Exception {
        String id = fake.addSandbox("proj-a", x -> {
            x.maxSpend = 2.0;
            x.spend = 0.1;
        }).id;
        LifecycleChanged a = sbx.setLifecycle(id, new LifecycleInput().idlePauseS(600));
        assertEquals(json("{\"idle_pause_s\":600}"), lastBody());
        assertEquals("PUT", fake.last().method());
        assertEquals("", fake.last().header("Idempotency-Key"));
        assertEquals(new LifecycleChanges(new LifecycleChanges.IdlePause(null, 600), null, null), a.changed());
        assertEquals(600, a.lifecycle().idlePauseS());
        assertFalse(a.asRecorded());

        LifecycleChanged b = sbx.setLifecycle(id, new LifecycleInput().maxSpend(9).removeMaxSpend().timeoutS(7200));
        assertEquals(json("{\"max_spend\":null,\"timeout_s\":7200}"), lastBody());
        assertEquals(new LifecycleChanges.MaxSpend(2.0, null), b.changed().maxSpend());
        assertTrue(b.changed().expiresAt().extended());
        assertNull(b.lifecycle().maxSpend());

        sbx.setLifecycle(id, new LifecycleInput().removeMaxSpend().maxSpend(3)); // the last of the two wins
        assertEquals(json("{\"max_spend\":3.0}"), lastBody());
    }

    @Test
    void setLifecycleWaitsOnA202AndOneChangeRunsAtATime() {
        String id = fake.addSandbox("proj-a", null).id;
        fake.edit(f -> f.pendingLifecycle = 2);
        LifecycleChanged a = sbx.setLifecycle(id, new LifecycleInput().idlePauseS(0)); // 0: never paused
        assertEquals(new LifecycleChanges.IdlePause(null, 0), a.changed().idlePauseS());
        assertEquals(3, fake.requestsTo("GET", "/requests/sandbox-lifecycle-" + id + "$").size());

        fake.edit(f -> f.pendingLifecycle = 1);
        Started<LifecycleChanged> s = sbx.startSetLifecycle(id, new LifecycleInput().timeoutS(600));
        assertFalse(s.isDone());
        String wf = s.pending().workflowId();
        assertEquals("sandbox-lifecycle-" + id, wf);
        assertEquals(RequestKind.LIFECYCLE, RequestKind.of(wf));
        assertEquals(Duration.ofMinutes(25), RequestKind.LIFECYCLE.limit());
        ReduException busy = fails(() -> sbx.setLifecycle(id, new LifecycleInput().timeoutS(600)));
        assertEquals(409, busy.status());
        assertTrue(busy.is(SandboxErrorCodes.LIFECYCLE_BUSY));
        assertEquals(wf, busy.workflowId());
        RequestState st = sbx.waitForRequest(wf, null);
        assertEquals(RequestKind.LIFECYCLE, st.kind());
        assertNotNull(st.lifecycle().changed().expiresAt());
    }

    @Test
    void setLifecycleRefusalsAndAFailureThatSaysWhatItApplied() {
        String id = fake.addSandbox("proj-a", x -> x.spend = 0.5).id;
        assertThrows(IllegalArgumentException.class, () -> sbx.setLifecycle(id, new LifecycleInput()));
        assertThrows(IllegalArgumentException.class, () -> sbx.setLifecycle(id, null));
        assertEquals(0, fake.requestsTo("PUT", "/lifecycle$").size());
        ReduException below = fails(() -> sbx.setLifecycle(id, new LifecycleInput().maxSpend(0.4)));
        assertEquals(409, below.status());
        assertTrue(below.is(SandboxErrorCodes.MAX_SPEND_BELOW_SPEND));
        fake.edit(f -> f.idlePauseChangeable = false);
        assertTrue(fails(() -> sbx.setLifecycle(id, new LifecycleInput().idlePauseS(60)))
                .is(SandboxErrorCodes.IDLE_PAUSE_NOT_CHANGEABLE));
        fake.edit(f -> {
            f.idlePauseChangeable = true;
            f.nextLifecycleFailure = FakeRedu.IDLE_PAUSE_OUTCOME_UNKNOWN
                    .withExtra(obj("applied", obj("max_spend", obj("from", null, "to", 5))));
        });
        ReduException e = fails(() -> sbx.setLifecycle(id, new LifecycleInput().maxSpend(5).idlePauseS(60)));
        assertEquals(502, e.status());
        assertTrue(e.is(SandboxErrorCodes.IDLE_PAUSE_OUTCOME_UNKNOWN));
        assertEquals(new LifecycleChanges(null, new LifecycleChanges.MaxSpend(null, 5.0), null),
                LifecycleChanges.appliedOf(e));
        assertNull(LifecycleChanges.appliedOf(below));
        // a 502 of redu's own is its answer, never sent again as a lost one
        assertTrue(Sandboxes.SANDBOX_ANSWER_CODES.contains("idle_pause_outcome_unknown"));
        assertEquals(3, fake.requestsTo("PUT", "/lifecycle$").size());
    }

    @Test
    void idlePauseAtCreateAndFork() throws Exception {
        Sandbox s = sbx.create(CreateSandboxInput.of("ubuntu-node").idlePauseS(120));
        assertEquals(120, lastBody().get("idle_pause_s").asInt());
        assertEquals(120, s.idlePauseS());
        Sandbox f = sbx.fork(s.id(), new ForkInput().idlePauseS(30));
        assertEquals(json("{\"idle_pause_s\":30}"), lastBody());
        assertEquals(30, f.idlePauseS());
        Sandbox g = sbx.fork(s.id()); // without it, the copy keeps the original's
        assertEquals(120, g.idlePauseS());
        assertNull(sbx.get(fake.addSandbox("proj-a", null).id).idlePauseS()); // none reported: null
    }

    // ---- limits and ended sandboxes

    @Test
    void limitsAnswerTheLimitsWhatCountsAndWhatIsLeft() {
        fake.addSandbox("proj-a", x -> {
            x.vcpus = 2;
            x.memoryMb = 2048;
        });
        fake.addSandbox("proj-a", x -> x.status = "paused");
        fake.addSandbox("proj-b", x -> x.vcpus = 4);
        fake.edit(f -> f.pendingLimits = 1);
        SandboxLimits l = sbx.limits();
        assertEquals(2, fake.requestsTo("GET", "^/v1/sandboxes/limits$").size());
        assertEquals(new SandboxLimits.Counts(10, 16, 32768, 100), l.limits());
        assertEquals(new SandboxLimits.Counts(2, 3, 3072, 8), l.used());
        assertEquals(new SandboxLimits.Counts(8, 13, 29696, 92), l.available());
        assertEquals(new SandboxLimits.ByStatus(0, 1, 1, 0), l.byStatus());
        assertEquals(new SandboxLimits.SnapshotCounts(10, 0), l.snapshots());
        assertTrue(l.raise().contains("support@redu.cloud"), l.raise());
        assertFalse(l.counted().isEmpty());
    }

    @Test
    void listEndedPagesWithLimitAndCursorAndGetEndedReadsOne() {
        Map<String, Object> old = fake.addEnded("proj-a", obj("end_reason", "expired"), 3 * 3_600_000L);
        Map<String, Object> mid = fake.addEnded("proj-a", obj("end_reason", "max_spend", "spend", 1, "max_spend", 1),
                2 * 3_600_000L);
        Map<String, Object> recent = fake.addEnded("proj-a", null, 3_600_000L);
        fake.addEnded("proj-b", null, 60_000L);
        EndedSandboxPage p1 = sbx.listEnded(new EndedListOptions().limit(2));
        assertEquals("ended", fake.last().query().get("state"));
        assertEquals("2", fake.last().query().get("limit"));
        assertEquals(List.of(recent.get("id"), mid.get("id")), p1.sandboxes().stream().map(EndedSandbox::id).toList());
        assertNotNull(p1.nextCursor());
        EndedSandboxPage p2 = sbx.listEnded(new EndedListOptions().limit(2).cursor(p1.nextCursor()));
        assertEquals(p1.nextCursor(), fake.last().query().get("cursor"));
        assertEquals(List.of(old.get("id")), p2.sandboxes().stream().map(EndedSandbox::id).toList());
        assertNull(p2.nextCursor());
        EndedSandboxPage all = sbx.listEnded();
        assertNull(fake.last().query().get("limit"));
        assertEquals(3, all.sandboxes().size());
        EndedSandbox one = sbx.getEnded((String) mid.get("id"));
        assertEquals("ended", fake.last().query().get("state"));
        assertEquals(mid.get("id"), one.id());
        assertEquals("ended", one.status());
        assertEquals(EndedSandbox.MAX_SPEND, one.endReason());
        assertEquals(1.0, one.spend(), 1e-12);
        assertEquals(1.0, one.maxSpend(), 1e-12);
        assertEquals(1024, one.memoryMb());
        assertNotNull(one.readableUntil());
        assertEquals(EndedSandbox.EXPIRED, p2.sandboxes().get(0).endReason());
    }

    @Test
    void getEndedOfALiveSandboxIsNotFoundAndTheBoundsAreRedus() {
        String live = fake.addSandbox("proj-a", null).id;
        ReduException e = fails(() -> sbx.getEnded(live));
        assertEquals(404, e.status());
        assertEquals("sandbox_not_found", e.code());
        assertEquals("validation_error", fails(() -> sbx.listEnded(new EndedListOptions().limit(101))).code());
        assertEquals(100, Sandboxes.ENDED_PAGE_MAX_LIMIT);
        int before = fake.seenCount();
        assertThrows(IllegalArgumentException.class, () -> sbx.listEnded(new EndedListOptions().cursor("")));
        assertThrows(IllegalArgumentException.class, () -> sbx.listEnded(new EndedListOptions().limit(-1)));
        assertEquals(before, fake.seenCount());
    }

    // ---- templates built from container images

    @Test
    void buildTemplateSendsRegistryAuthOnceAndNeverShowsIt() throws Exception {
        TemplateBuildInput in = TemplateBuildInput.of("my-py", "ghcr.io/acme/app:1.0").memoryMb(2048)
                .registryAuth("acme", "tok-secret");
        assertFalse(in.toString().contains("tok-secret"), in.toString());
        assertTrue(in.toString().contains("registryAuth=<redacted>"), in.toString());
        TemplateBuild b = sbx.buildTemplate(in);
        assertEquals("/v1/sandboxes/templates/builds", fake.last().path());
        assertEquals(json("{\"name\":\"my-py\",\"image\":\"ghcr.io/acme/app:1.0\",\"memory_mb\":2048,"
                + "\"registry_auth\":{\"username\":\"acme\",\"password\":\"tok-secret\"}}"), lastBody());
        assertEquals("", fake.last().header("Idempotency-Key"));
        assertEquals("my-py", b.name());
        assertEquals(TemplateBuild.QUEUED, b.status());
        assertNull(b.templateId());
        assertEquals(2048, b.memoryMb());
        assertFalse(b.isEnded());
        assertFalse(b.toString().contains("tok-secret"));
        assertEquals("GBP", b.price().currency());
        assertNull(b.price().perMonth());
        assertEquals(List.of(b.id()), sbx.listTemplateBuilds().stream().map(TemplateBuild::id).toList());
        fake.finishBuild(b.id(), "done");
        TemplateBuild done = sbx.getTemplateBuild(b.id());
        assertEquals(TemplateBuild.DONE, done.status());
        assertTrue(done.isEnded());
        assertTrue(done.log().contains("registering"), done.log());
        assertNotNull(done.templateId());
        assertNotNull(done.price().perMonth());
        // a create from one's own template, by its id
        Sandbox s = sbx.create(CreateSandboxInput.of(done.templateId()));
        assertEquals("my-py", s.template());
    }

    @Test
    void buildTemplateWaitsOnA202UntilIts201() {
        fake.edit(f -> f.pendingBuild = 2);
        TemplateBuild b = sbx.buildTemplate(TemplateBuildInput.of("slow", "python:3.12"));
        assertEquals(TemplateBuild.QUEUED, b.status());
        List<FakeRedu.Seen> reads = fake.requestsTo("GET", "/requests/sandbox-template-build-");
        assertEquals(3, reads.size());
        String wf = reads.get(0).path().substring(reads.get(0).path().lastIndexOf('/') + 1);
        assertEquals(RequestKind.TEMPLATE_BUILD, RequestKind.of(wf));
        assertEquals(Duration.ofMinutes(12), RequestKind.TEMPLATE_BUILD.limit());
        assertNull(RequestKind.of("sandbox-template-build-get-" + U + "-" + U));

        fake.edit(f -> f.pendingBuild = 1);
        fake.finishBuild(b.id(), "failed");
        Started<TemplateBuild> s = sbx.startBuildTemplate(TemplateBuildInput.of("later", "python:3.12"));
        assertFalse(s.isDone());
        assertEquals("later", sbx.waitForRequest(s.pending().workflowId(), null).build().name());
    }

    @Test
    void oneBuildAtATimeANameOnceAndTheClientsOwnChecks() {
        sbx.buildTemplate(TemplateBuildInput.of("one", "python:3.12"));
        ReduException busy = fails(() -> sbx.buildTemplate(TemplateBuildInput.of("two", "python:3.12")));
        assertEquals(409, busy.status());
        assertTrue(busy.is(SandboxErrorCodes.TEMPLATE_BUILD_IN_PROGRESS));
        assertThrows(NullPointerException.class, () -> TemplateBuildInput.of("x", null));
        assertThrows(IllegalArgumentException.class, () -> TemplateBuildInput.of("x", "y").registryAuth("u", null));
        assertThrows(IllegalArgumentException.class, () -> sbx.buildTemplate(null));
        fake.edit(f -> f.builds.values().forEach(x -> x.status = "done"));
        assertEquals("validation_error", fails(() -> sbx.buildTemplate(TemplateBuildInput.of("x", "python:3.12")
                .memoryMb(512))).code());
        assertEquals("validation_error", fails(() -> sbx.buildTemplate(TemplateBuildInput.of("x", "../etc"))).code());
    }

    @Test
    void cancelTemplateBuildCancelsFinishesOrForgets() {
        TemplateBuild b = sbx.buildTemplate(TemplateBuildInput.of("c1", "python:3.12"));
        TemplateBuildCancel c = sbx.cancelTemplateBuild(b.id());
        assertEquals("DELETE", fake.last().method());
        assertEquals(b.id(), c.id());
        assertEquals(TemplateBuildCancel.CANCELLING, c.status());
        assertNotNull(c.message());
        fake.finishBuild(b.id(), "registering");
        TemplateBuildCancel f = sbx.cancelTemplateBuild(b.id());
        assertEquals(TemplateBuildCancel.FINISHING, f.status());
        assertNotNull(f.hint());
        fake.finishBuild(b.id(), "failed");
        assertEquals(new TemplateBuildCancel(b.id(), TemplateBuildCancel.FORGOTTEN, null, null, null),
                sbx.cancelTemplateBuild(b.id()));
        ReduException e = fails(() -> sbx.cancelTemplateBuild(b.id()));
        assertEquals(404, e.status());
        assertTrue(e.is(SandboxErrorCodes.TEMPLATE_BUILD_NOT_FOUND));
        fake.inject(Injection.on("DELETE", "/templates/builds/").respond(Resp.json(202, obj("status", "pending",
                "workflow_id", "sandbox-template-build-delete-" + U + "-" + U, "message", "Ask again in a moment."))));
        TemplateBuildCancel p = sbx.cancelTemplateBuild(U);
        assertEquals(TemplateBuildCancel.PENDING, p.status());
        assertEquals("sandbox-template-build-delete-" + U + "-" + U, p.workflowId());
    }

    String builtTemplate(String name) {
        TemplateBuild b = sbx.buildTemplate(TemplateBuildInput.of(name, "python:3.12"));
        return fake.finishBuild(b.id(), "done").templateId;
    }

    @Test
    void deleteTemplateRefusedWhileSnapshotsNeedItThenWaitedOn() throws Exception {
        String tid = builtTemplate("d1");
        fake.edit(f -> f.privateTemplates.get(tid).snapshots.add(obj("id", U, "name", "before-upgrade")));
        ReduException e = fails(() -> sbx.deleteTemplate(tid));
        assertEquals(409, e.status());
        assertTrue(e.is(SandboxErrorCodes.TEMPLATE_IN_USE));
        assertEquals(json("[{\"id\":\"" + U + "\",\"name\":\"before-upgrade\"}]"), e.details().get("snapshots"));
        fake.edit(f -> {
            f.privateTemplates.get(tid).snapshots.clear();
            f.pendingTemplateDelete = 1;
        });
        sbx.deleteTemplate(tid);
        List<FakeRedu.Seen> reads = fake.requestsTo("GET", "/requests/sandbox-template-delete-");
        assertEquals(2, reads.size());
        String wf = reads.get(0).path().substring(reads.get(0).path().lastIndexOf('/') + 1);
        assertEquals(RequestKind.DELETE_TEMPLATE, RequestKind.of(wf));
        assertEquals(Duration.ofMinutes(10), RequestKind.DELETE_TEMPLATE.limit());
        assertTrue(fake.privateTemplates.isEmpty());
        ReduException gone = fails(() -> sbx.deleteTemplate(tid));
        assertEquals(404, gone.status());
        assertEquals("template_not_found", gone.code());
    }

    @Test
    void startDeleteTemplateHandsBackThe202AndItsFailureNamesTheSnapshots() throws Exception {
        String tid = builtTemplate("d2");
        fake.edit(f -> {
            f.privateTemplates.get(tid).snapshots.add(obj("id", U, "name", null));
            f.pendingTemplateDelete = 1;
        });
        Started<Void> s = sbx.startDeleteTemplate(tid);
        assertFalse(s.isDone());
        String wf = s.pending().workflowId();
        assertTrue(wf.startsWith("sandbox-template-delete-" + tid + "-"), wf);
        ReduException e = fails(() -> sbx.waitForRequest(wf, null));
        assertTrue(e.is(SandboxErrorCodes.TEMPLATE_IN_USE));
        assertEquals(wf, e.workflowId());
        assertEquals(json("[{\"id\":\"" + U + "\",\"name\":null}]"), e.details().get("snapshots"));
    }

    // ---- secrets

    @Test
    void secretsAtCreateAreReadAsNamesAndHostsOnly() throws Exception {
        Sandbox s = sbx.create(CreateSandboxInput.of("ubuntu-node")
                .secrets(SecretInput.of("OPENAI_API_KEY", SECRET_VALUE, "api.openai.com")));
        assertEquals(json("[{\"name\":\"OPENAI_API_KEY\",\"value\":\"" + SECRET_VALUE
                + "\",\"hosts\":[\"api.openai.com\"]}]"), lastBody().get("secrets"));
        assertEquals(List.of(new SecretView("OPENAI_API_KEY", List.of("api.openai.com"))), s.secrets());
        Sandbox again = sbx.get(s.id());
        assertEquals(s.secrets(), again.secrets());
        assertFalse(again.toString().contains(SECRET_VALUE));
        assertTrue(sbx.create(CreateSandboxInput.of("ubuntu-node")).secrets().isEmpty());
        // a name also in env is redu's to refuse
        assertEquals("validation_error", fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node")
                .env(Map.of("TOKEN", "x")).secrets(List.of(SecretInput.of("TOKEN", SECRET_VALUE, "a.example.com")))))
                .code());
    }

    @Test
    void setSecretsReplacesThemAndRemoveSecretsRemovesThem() throws Exception {
        String id = fake.addSandbox("proj-a", null).id;
        SandboxSecrets a = sbx.setSecrets(id, List.of(SecretInput.of("TOKEN", SECRET_VALUE, "api.example.com",
                "API.Example.com.")));
        assertEquals("PUT", fake.last().method());
        assertEquals(json("{\"secrets\":[{\"name\":\"TOKEN\",\"value\":\"" + SECRET_VALUE
                + "\",\"hosts\":[\"api.example.com\",\"API.Example.com.\"]}]}"), lastBody());
        assertEquals(new SandboxSecrets(id, List.of(new SecretView("TOKEN", List.of("api.example.com")))), a);
        fake.edit(f -> f.pendingSecrets = 1);
        SandboxSecrets r = sbx.removeSecrets(id);
        assertNull(fake.requestsTo("DELETE", "/secrets$").get(0).body());
        assertEquals(new SandboxSecrets(id, List.of()), r);
        assertEquals(2, fake.requestsTo("GET", "/requests/sandbox-secrets-" + id + "$").size());
        assertEquals(RequestKind.SECRETS, RequestKind.of("sandbox-secrets-" + id));
        assertEquals(Duration.ofMinutes(55), RequestKind.SECRETS.limit());
        assertTrue(sbx.startSetSecrets(id, List.of()).isDone());
        assertEquals(json("{\"secrets\":[]}"), lastBody());
    }

    @Test
    void aSecretsValueIsNeverShown() {
        String id = fake.addSandbox("proj-a", null).id;
        SecretInput secret = SecretInput.of("TOKEN", SECRET_VALUE, "api.example.com");
        assertFalse(secret.toString().contains(SECRET_VALUE), secret.toString());
        ReduException bad = fails(() -> sbx.setSecrets(id, List.of(SecretInput.of("lower", SECRET_VALUE,
                "api.example.com"))));
        assertEquals("validation_error", bad.code());
        assertFalse(shown(bad).contains(SECRET_VALUE), shown(bad));
        fake.edit(f -> f.nextSecretsFailure = FakeRedu.SECRETS_OUTCOME_UNKNOWN);
        ReduException lost = fails(() -> sbx.setSecrets(id, List.of(secret)));
        assertEquals(502, lost.status());
        assertTrue(lost.is(SandboxErrorCodes.SECRETS_OUTCOME_UNKNOWN));
        assertFalse(shown(lost).contains(SECRET_VALUE), shown(lost));
        // redu's own 502: thrown at once, never sent again
        assertEquals(2, fake.requestsTo("PUT", "/secrets$").size());
        // what the client refuses before sending names the secret by its place and name
        IllegalArgumentException noHosts = assertThrows(IllegalArgumentException.class,
                () -> sbx.setSecrets(id, List.of(new SecretInput("TOKEN", SECRET_VALUE, null))));
        assertFalse(noHosts.getMessage().contains(SECRET_VALUE), noHosts.getMessage());
        assertTrue(noHosts.getMessage().contains("secrets[0] (TOKEN)"), noHosts.getMessage());
        IllegalArgumentException noName = assertThrows(IllegalArgumentException.class,
                () -> sbx.create(CreateSandboxInput.of("ubuntu-node").secrets(SecretInput.of(null, SECRET_VALUE, "a.b"))));
        assertFalse(noName.getMessage().contains(SECRET_VALUE), noName.getMessage());
        assertThrows(IllegalArgumentException.class, () -> sbx.setSecrets(id, null));
        assertEquals(2, fake.requestsTo("PUT", "/secrets$").size());
    }

    @Test
    void oneChangeOfSecretsAtATimeAndSecretsUnsupported() {
        String id = fake.addSandbox("proj-a", null).id;
        fake.edit(f -> f.pendingSecrets = 3);
        assertFalse(sbx.startRemoveSecrets(id).isDone());
        ReduException busy = fails(() -> sbx.setSecrets(id, List.of()));
        assertTrue(busy.is(SandboxErrorCodes.SECRETS_CHANGE_BUSY));
        assertEquals("sandbox-secrets-" + id, busy.workflowId());
        String other = fake.addSandbox("proj-a", null).id;
        fake.edit(f -> f.nextSecretsFailure = FakeRedu.SECRETS_UNSUPPORTED);
        assertTrue(fails(() -> sbx.setSecrets(other, List.of())).is(SandboxErrorCodes.SECRETS_UNSUPPORTED));
    }

    // ---- SSH

    @Test
    void sshUnavailableWhereThePlatformHasNone() {
        String id = fake.addSandbox("proj-a", null).id;
        assertTrue(fails(() -> sbx.getSsh(id)).is(SandboxErrorCodes.SSH_UNAVAILABLE));
        assertTrue(fails(() -> sbx.openSsh(id)).is(SandboxErrorCodes.SSH_UNAVAILABLE));
        assertTrue(fails(() -> sbx.addSshKey(id, KEY)).is(SandboxErrorCodes.SSH_UNAVAILABLE));
    }

    @Test
    void addGetAndRemoveSshKeys() throws Exception {
        fake.edit(f -> f.streams = true);
        String id = fake.addSandbox("proj-a", null).id;
        SandboxSsh added = sbx.addSshKey(id, KEY);
        assertEquals("/v1/sandboxes/" + id + "/ssh/keys", fake.last().path());
        assertEquals(json("{\"key\":\"" + KEY + "\"}"), lastBody());
        assertEquals(SandboxSsh.RUNNING, added.server());
        assertEquals(1, added.keys().size());
        String fp = added.keys().get(0).fingerprint();
        assertTrue(fp.startsWith("SHA256:"), fp);
        assertEquals("ssh-ed25519", added.keys().get(0).type());
        assertEquals("me@laptop", added.keys().get(0).comment());
        assertEquals("root", added.connect().user());
        assertTrue(added.connect().sshConfig().contains(id));
        assertEquals(1, added.hostKeys().size());
        assertTrue(added.knownHosts().get(0).startsWith(id + " "));
        assertEquals(fp, sbx.getSsh(id).keys().get(0).fingerprint());
        SandboxSsh removed = sbx.removeSshKey(id, fp);
        // the fingerprint's + and / are sent escaped, so they arrive as they are
        assertEquals(fp, fake.last().query().get("fingerprint"));
        assertTrue(removed.keys().isEmpty());
        sbx.addSshKey(id, KEY);
        SandboxSsh none = sbx.removeAllSshKeys(id);
        assertEquals("true", fake.last().query().get("all"));
        assertEquals(SandboxSsh.STOPPED, none.server());
        assertTrue(none.keys().isEmpty());
    }

    @Test
    void aChangeOfKeysThatAnswers202IsWaitedOn() {
        fake.edit(f -> {
            f.streams = true;
            f.pendingSsh = 1;
        });
        String id = fake.addSandbox("proj-a", null).id;
        assertEquals(1, sbx.addSshKey(id, KEY).keys().size());
        assertEquals(2, fake.requestsTo("GET", "/requests/sandbox-ssh-keys-" + id + "$").size());
        fake.edit(f -> f.pendingSsh = 1);
        Started<SandboxSsh> s = sbx.startRemoveAllSshKeys(id);
        assertFalse(s.isDone());
        assertEquals("sandbox-ssh-revoke-" + id, s.pending().workflowId());
        assertEquals(RequestKind.SSH_KEYS, RequestKind.of(s.pending().workflowId()));
        assertEquals(RequestKind.SSH_KEYS, RequestKind.of("sandbox-ssh-keys-" + id));
        assertEquals(Duration.ofMinutes(170), RequestKind.SSH_KEYS.limit());
        RequestState st = sbx.waitForRequest(s.pending().workflowId(), null);
        assertTrue(st.ssh().keys().isEmpty());
        fake.edit(f -> f.pendingSsh = 3);
        sbx.startAddSshKey(id, KEY);
        ReduException busy = fails(() -> sbx.removeSshKey(id, "SHA256:" + "A".repeat(43)));
        assertTrue(busy.is(SandboxErrorCodes.SSH_KEYS_BUSY));
        assertEquals("sandbox-ssh-keys-" + id, busy.workflowId());
    }

    @Test
    void aKeyReduRefusesIsNotEchoed() {
        fake.edit(f -> f.streams = true);
        String id = fake.addSandbox("proj-a", null).id;
        ReduException e = fails(() -> sbx.addSshKey(id, "-----BEGIN OPENSSH PRIVATE KEY----- abc"));
        assertEquals("validation_error", e.code());
        assertFalse(shown(e).contains("PRIVATE KEY"), shown(e));
        int before = fake.seenCount();
        assertThrows(IllegalArgumentException.class, () -> sbx.addSshKey(id, ""));
        assertThrows(IllegalArgumentException.class, () -> sbx.removeSshKey(id, ""));
        assertEquals(before, fake.seenCount());
    }

    @Test
    void openSshAnswersTheUrlTheOneTimeTokenKnownHostsAndACommand() throws Exception {
        fake.edit(f -> f.streams = true);
        String id = fake.addSandbox("proj-a", null).id;
        SshSession o = sbx.openSsh(id, 600);
        assertEquals(json("{\"idle_timeout_s\":600}"), lastBody());
        assertEquals("websocket", o.kind());
        assertEquals(lastToken(), o.token());
        assertEquals(600, o.idleTimeoutS());
        assertEquals(2, o.subprotocols().size());
        assertEquals("root", o.user());
        assertTrue(o.ssh().contains(o.token()));
        assertFalse(o.knownHosts().isEmpty());
        assertFalse(o.toString().contains(o.token()), o.toString());
        sbx.openSsh(id);
        assertNull(fake.last().body());
        assertThrows(IllegalArgumentException.class, () -> sbx.openSsh(id, -1));
    }

    @Test
    void openSshAsksAgainAfterA202UpToTheAttempts() {
        fake.edit(f -> {
            f.streams = true;
            f.pendingSessions = 1;
        });
        String id = fake.addSandbox("proj-a", null).id;
        String token = sbx.openSsh(id).token();
        assertEquals(lastToken(), token);
        assertEquals(2, fake.requestsTo("POST", "/ssh$").size());
        fake.edit(f -> f.pendingSessions = Sandboxes.SESSION_OPEN_ATTEMPTS);
        ReduException e = fails(() -> sbx.openSsh(id));
        assertEquals(202, e.status());
        assertEquals(ReduException.STILL_PENDING, e.code());
        assertTrue(e.workflowId().startsWith("sandbox-stream-ssh-"), e.workflowId());
        assertFalse(e.hint().isEmpty());
        assertEquals(2 + Sandboxes.SESSION_OPEN_ATTEMPTS, fake.requestsTo("POST", "/ssh$").size());
        fake.edit(f -> f.pendingSessions = 1);
        Started<SshSession> p = sbx.startOpenSsh(id, 0);
        assertFalse(p.isDone());
        assertEquals("pending", p.pending().status());
        assertTrue(p.pending().workflowId().startsWith("sandbox-stream-ssh-"));
    }

    @Test
    void anAnswerThisClientDoesNotKnowNeverCarriesTheToken() {
        fake.edit(f -> f.streams = true);
        String id = fake.addSandbox("proj-a", null).id;
        fake.inject(Injection.on("POST", "/ssh$").respond(Resp.json(200, Map.of("token", "tok-should-not-leak"))));
        ReduException e = fails(() -> sbx.openSsh(id));
        assertEquals(ReduException.UNEXPECTED_ANSWER, e.code());
        assertNull(e.details());
        assertFalse(shown(e).contains("tok-should-not-leak"));
        fake.inject(Injection.on("POST", "/terminal$").respond(Resp.json(201, Map.of("kind", "websocket", "token",
                "tok-should-not-leak-2"))));
        ReduException t = fails(() -> sbx.openTerminal(id));
        assertEquals(ReduException.UNEXPECTED_ANSWER, t.code());
        assertNull(t.details());
        assertFalse(shown(t).contains("tok-should-not-leak-2"));
    }

    // ---- the terminal over the platform's websocket

    @Test
    void aTerminalOverTheWebsocketForAPrivateSandbox() throws Exception {
        fake.edit(f -> f.streams = true);
        String id = fake.addSandbox("proj-a", null).id;
        OpenedTerminal opened = sbx.openTerminal(id, new TerminalInput().cols(120).rows(40).idleTimeoutS(300), null);
        assertEquals(json("{\"cols\":120,\"rows\":40,\"idle_timeout_s\":300}"), lastBody());
        assertEquals(OpenedTerminal.KIND_WEBSOCKET, opened.kind());
        assertNull(opened.asWeb());
        TerminalSession t = assertInstanceOf(TerminalSession.class, opened);
        assertEquals(lastToken(), t.token());
        assertEquals(300, t.idleTimeoutS());
        assertTrue(t.url().startsWith("wss://"), t.url());
        assertNotNull(t.note());
        assertEquals(t.subprotocols().get(0), t.protocol());
        assertFalse(t.toString().contains(t.token()), t.toString());
        TerminalClosed c = sbx.closeTerminal(id);
        assertEquals(TerminalClosed.PLATFORM_ENDED, c.platformTerminals());
        assertEquals(1, c.platformTerminalsEnded());
        assertNotNull(c.platformTerminalsNote());
    }

    @Test
    void aWebsocketTerminalThatAnswers202IsOpenedAgain() {
        fake.edit(f -> {
            f.streams = true;
            f.pendingSessions = 2;
        });
        String id = fake.addSandbox("proj-a", null).id;
        assertNotNull(sbx.openTerminal(id).asSession());
        assertEquals(3, fake.requestsTo("POST", "/terminal$").size());
        fake.edit(f -> f.pendingSessions = 1);
        Started<OpenedTerminal> p = sbx.startOpenTerminal(id);
        assertFalse(p.isDone());
        assertTrue(p.pending().workflowId().startsWith("sandbox-stream-terminal-"));
        assertNull(p.pending().password());
        assertNull(p.pending().kind());
        fake.edit(f -> f.pendingSessions = Sandboxes.SESSION_OPEN_ATTEMPTS);
        ReduException e = fails(() -> sbx.openTerminal(id));
        assertEquals(202, e.status());
        assertEquals(ReduException.STILL_PENDING, e.code());
        assertTrue(e.workflowId().startsWith("sandbox-stream-terminal-"));
    }

    @Test
    void withoutItAPublicSandboxGetsTheWebTerminal() {
        String id = fake.addSandbox("proj-a", x -> x.isPublic = true).id;
        Terminal t = assertInstanceOf(Terminal.class, sbx.openTerminal(id, new TerminalInput().cols(100), null));
        assertEquals(OpenedTerminal.KIND_WEB, t.kind());
        String[] pw = new String[1];
        fake.edit(f -> pw[0] = f.passwords.get(f.passwords.size() - 1));
        assertEquals(pw[0], t.password());
        TerminalClosed c = sbx.closeTerminal(id);
        assertEquals(TerminalClosed.STOPPED, c.terminal());
        assertEquals(TerminalClosed.PLATFORM_NOT_CLOSED, c.platformTerminals());
        assertNull(c.platformTerminalsEnded());
        assertEquals("sandbox_not_public", fails(() -> sbx.openTerminal(fake.addSandbox("proj-a", null).id)).code());
    }

    // ---- requests, error codes

    @Test
    void theNewRequestKindsAndTheirShapes() {
        String u = "11111111-2222-4333-8444-555555555555";
        assertEquals(RequestKind.LIFECYCLE, RequestKind.of("sandbox-lifecycle-" + u));
        assertEquals(RequestKind.SECRETS, RequestKind.of("SANDBOX-SECRETS-" + u));
        assertEquals(RequestKind.SSH_KEYS, RequestKind.of("sandbox-ssh-keys-" + u));
        assertEquals(RequestKind.SSH_KEYS, RequestKind.of("sandbox-ssh-revoke-" + u));
        assertEquals(RequestKind.TEMPLATE_BUILD, RequestKind.of("sandbox-template-build-" + u));
        assertEquals(RequestKind.DELETE_TEMPLATE, RequestKind.of("sandbox-template-delete-" + u + "-" + u));
        assertNull(RequestKind.of("sandbox-template-delete-" + u));
        assertNull(RequestKind.of("sandbox-stream-terminal-" + u + "-" + u));
        assertEquals(RequestKind.TAKE_SNAPSHOT, RequestKind.of("sandbox-snapshot-" + u));
        assertEquals(RequestKind.DELETE_SNAPSHOT, RequestKind.of("sandbox-snapshot-delete-" + u + "-" + u));
    }

    @Test
    void redusOwn5xxOfTheseRoutesAreItsAnswerNotALostOne() {
        for (String code : List.of("idle_pause_outcome_unknown", "usage_not_current", "secrets_failed",
                "secrets_outcome_unknown", "ssh_failed", "ssh_outcome_unknown", "command_stop_unconfirmed",
                "lifecycle_busy", "idle_pause_not_changeable", "idle_pause_change_unsupported", "max_spend_below_spend",
                "spend_cap_reached", "template_build_in_progress", "template_build_not_found",
                "template_build_rate_limited", "template_build_refused", "template_builds_unavailable",
                "template_in_use", "template_limit_reached", "template_name_taken", "secrets_change_busy",
                "secrets_unavailable", "secrets_unsupported", "secrets_refused", "secrets_need_egress_filtering",
                "ssh_keys_busy", "ssh_unavailable", "ssh_unsupported", "ssh_keys_revoked", "ssh_key_refused",
                "denied_by_sandbox_rules", "terminal_unavailable", "sessions_not_closable")) {
            assertTrue(Sandboxes.SANDBOX_ANSWER_CODES.contains(code), code);
        }
        // a read that gets one is not read again
        fake.edit(f -> f.streams = true);
        String id = fake.addSandbox("proj-a", null).id;
        fake.inject(Injection.on("GET", "/ssh$").respond(envelope(502, "ssh_failed", "The SSH server did not start.")));
        assertTrue(fails(() -> sbx.getSsh(id)).is(SandboxErrorCodes.SSH_FAILED));
        assertEquals(1, fake.requestsTo("GET", "/ssh$").size());
        // a 503 without a code of redu's is
        fake.inject(Injection.on("GET", "/lifecycle$").respond(Support.proxyPage(503)));
        assertEquals(id, sbx.getLifecycle(id).id());
        assertEquals(2, fake.requestsTo("GET", "/lifecycle$").size());
    }

    @Test
    void aBuildsOwn429IsNeverSentAgain() {
        fake.edit(f -> f.nextBuildFailure = FakeRedu.TEMPLATE_BUILD_RATE_LIMITED);
        ReduException e = fails(() -> sbx.buildTemplate(TemplateBuildInput.of("r", "python:3.12")));
        assertEquals(429, e.status());
        assertTrue(e.is(SandboxErrorCodes.TEMPLATE_BUILD_RATE_LIMITED));
        assertEquals(1, fake.requestsTo("POST", "/templates/builds$").size());
        assertTrue(sbx.listTemplateBuilds().isEmpty());
    }
}
