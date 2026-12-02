package cloud.redu.sandbox;

import static cloud.redu.sandbox.Support.client;
import static cloud.redu.sandbox.Support.envelope;
import static cloud.redu.sandbox.Support.fails;
import static cloud.redu.sandbox.Support.proxyPage;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cloud.redu.sandbox.FakeRedu.Injection;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SandboxesTest {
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

    static JsonNode json(String s) throws Exception {
        return FakeRedu.M.readTree(s);
    }

    // ---- reads

    @Test
    void templates() {
        List<Template> ts = sbx.templates();
        assertEquals(1, ts.size());
        assertEquals("ubuntu-node", ts.get(0).name());
        assertEquals(1, ts.get(0).vcpus());
        assertEquals(1024, ts.get(0).memoryMb());
        assertNull(ts.get(0).price());
    }

    @Test
    void templatePriceWithBillingIsFloatingPoint() {
        fake.edit(f -> f.spendCaps = true);
        SandboxPrice p = sbx.templates().get(0).price();
        assertEquals("GBP", p.currency());
        assertEquals(0.038, p.cpuPerVcpuHourBusy(), 1e-12);
        assertEquals(0.012, p.memoryPerGbHour(), 1e-12);
        assertEquals(0.012, p.idlePerHour(), 1e-9);
        assertEquals(0.05, p.busyPerHour(), 1e-9);
    }

    @Test
    void readPendingIsAskedAgain() {
        fake.edit(f -> f.pendingTemplates = 2);
        assertEquals(1, sbx.templates().size());
        assertEquals(3, fake.requestsTo("GET", "templates").size());
    }

    @Test
    void readPendingThreeTimesIsStillPending() {
        fake.edit(f -> f.pendingList = 3);
        ReduException e = fails(() -> sbx.list());
        assertEquals(ReduException.STILL_PENDING, e.code());
        assertEquals(202, e.status());
        assertTrue(e.workflowId().startsWith("sandbox-list-"), e.workflowId());
        assertEquals(3, fake.requestsTo("GET", "^/v1/sandboxes$").size());
    }

    @Test
    void readWithDroppedConnectionIsReadAgain() {
        fake.addSandbox("proj-a", null);
        fake.inject(Injection.on("GET", "^/v1/sandboxes$").drop());
        assertEquals(1, sbx.list().size());
    }

    @Test
    void aBusyReadIsReadAgain() {
        FakeRedu.FSandbox s = fake.addSandbox("proj-a", null);
        fake.inject(Injection.on("GET", "^/v1/sandboxes/" + s.id + "$")
                .respond(envelope(429, "sandbox_busy", "Too many commands.")));
        assertEquals(s.id, sbx.get(s.id).id());
        assertEquals(2, fake.requestsTo("GET", "^/v1/sandboxes/" + s.id + "$").size());
    }

    @Test
    void readRefusalIsNotRetried() {
        String id = UUID.randomUUID().toString();
        ReduException e = fails(() -> sbx.get(id));
        assertEquals(404, e.status());
        assertEquals("sandbox_not_found", e.code());
        assertFalse(e.hint().isEmpty());
        assertEquals(1, fake.requestsTo("GET", id).size());
    }

    @Test
    void listShowsOnlyTheCallersLiveSandboxes() {
        FakeRedu.FSandbox mine = fake.addSandbox("proj-a", s -> s.name = "mine");
        fake.addSandbox("proj-b", null);
        List<Sandbox> l = sbx.list();
        assertEquals(1, l.size());
        assertEquals(mine.id, l.get(0).id());
        assertEquals("mine", l.get(0).name());
        assertEquals("running", l.get(0).status());
        assertNotNull(l.get(0).expiresAt());
        assertTrue(l.get(0).dns().isEmpty());
        ReduException e = fails(() -> client(fake, FakeRedu.KEY_OTHER).sandboxes().get(mine.id));
        assertEquals("sandbox_not_found", e.code());
    }

    @Test
    void pathSegmentsAreEscapedAndEmptyIdRefused() {
        fails(() -> sbx.get("a/b c"));
        assertEquals("/v1/sandboxes/a%2Fb%20c", fake.last().path());
        int before = fake.seenCount();
        assertThrows(IllegalArgumentException.class, () -> sbx.get(""));
        assertThrows(IllegalArgumentException.class, () -> sbx.delete(null));
        assertThrows(IllegalArgumentException.class, () -> sbx.removePublicName(UUID.randomUUID().toString(), ""));
        assertEquals(before, fake.seenCount());
    }

    // ---- create

    @Test
    void createSendsOnlyGivenFields() throws Exception {
        Sandbox sb = sbx.create(CreateSandboxInput.of("ubuntu-node"));
        assertEquals("running", sb.status());
        assertEquals("ubuntu-node", sb.template());
        assertFalse(sb.isPublic());
        assertNull(sb.spend());
        assertEquals(json("{\"template\":\"ubuntu-node\"}"), fake.last().body());
        assertEquals("application/json", fake.last().header("Content-Type"));
        assertEquals("", fake.last().header("Idempotency-Key"));
    }

    @Test
    void createAllFields() throws Exception {
        fake.edit(f -> f.spendCaps = true);
        Sandbox sb = sbx.create(CreateSandboxInput.of("ubuntu-node").name("build-42").timeoutS(7200)
                .env(Map.of("NODE_ENV", "test")).isPublic(true).maxSpend(2.5));
        assertEquals(json("{\"template\":\"ubuntu-node\",\"name\":\"build-42\",\"timeout_s\":7200,"
                + "\"env\":{\"NODE_ENV\":\"test\"},\"public\":true,\"max_spend\":2.5}"), fake.last().body());
        assertEquals("build-42", sb.name());
        assertTrue(sb.isPublic());
        assertEquals(2.5, sb.maxSpend());
        assertEquals(0.0, sb.spend());
        assertNull(sb.spendUpdatedAt());
    }

    @Test
    void maxSpendRefusedByAnApiWithoutSpendCaps() {
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").maxSpend(2)));
        assertEquals(400, e.status());
        assertEquals("validation_error", e.code());
        assertTrue(e.reduMessage().contains("max_spend"), e.reduMessage());
    }

    @Test
    void createPendingIsWaitedOn() {
        fake.edit(f -> f.pendingCreate = 2);
        Sandbox sb = sbx.create(CreateSandboxInput.of("ubuntu-node").name("slow"));
        assertEquals("slow", sb.name());
        assertEquals(3, fake.requestsTo("GET", "/requests/sandbox-create-").size());
    }

    @Test
    void startCreateHandsBackThePendingRequest() {
        fake.edit(f -> f.pendingCreate = 1);
        Started<Sandbox> s = sbx.startCreate(CreateSandboxInput.of("ubuntu-node"), null);
        assertFalse(s.isDone());
        assertNull(s.value());
        assertEquals("pending", s.pending().status());
        assertEquals(RequestKind.CREATE, RequestKind.of(s.pending().workflowId()));
        RequestState first = sbx.getRequest(s.pending().workflowId());
        assertFalse(first.done());
        assertFalse(first.message().isEmpty());
        RequestState st = sbx.waitForRequest(s.pending().workflowId(), null);
        assertTrue(st.done());
        assertEquals(RequestKind.CREATE, st.kind());
        assertNotNull(st.sandbox());
    }

    @Test
    void createFailureAfter202IsThatFailureWithWorkflowId() {
        fake.edit(f -> {
            f.pendingCreate = 1;
            f.nextCreateFailure = FakeRedu.QUOTA;
        });
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node")));
        assertEquals(409, e.status());
        assertEquals("quota_exceeded", e.code());
        assertTrue(e.workflowId().startsWith("sandbox-create-"), e.workflowId());
    }

    @Test
    void requestReadMissIsReadAgain() {
        fake.edit(f -> f.pendingCreate = 1);
        fake.inject(Injection.on("GET", "/requests/").respond(proxyPage(502)));
        fake.inject(Injection.on("GET", "/requests/").respond(envelope(429, "rate_limited", "Slow down.")
                .header("Retry-After", "0")));
        assertNotNull(sbx.create(CreateSandboxInput.of("ubuntu-node")).id());
    }

    @Test
    void requestFailedOnceIsReadAgainTwiceIsTheOutcome() {
        fake.edit(f -> f.pendingCreate = 1);
        fake.inject(Injection.on("GET", "/requests/").respond(envelope(500, "sandbox_request_failed", "failed")));
        assertNotNull(sbx.create(CreateSandboxInput.of("ubuntu-node")).id());

        fake.edit(f -> f.pendingCreate = 1);
        fake.inject(Injection.on("GET", "/requests/").times(2)
                .respond(envelope(500, "sandbox_request_failed", "failed")));
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node")));
        assertEquals("sandbox_request_failed", e.code());
        assertTrue(e.workflowId().startsWith("sandbox-create-"));
    }

    @Test
    void requestOfAnotherProjectIsNotFound() {
        fake.edit(f -> f.pendingCreate = 5);
        String wf = sbx.startCreate(CreateSandboxInput.of("ubuntu-node"), null).pending().workflowId();
        ReduException e = fails(() -> client(fake, FakeRedu.KEY_OTHER).sandboxes().getRequest(wf));
        assertEquals(404, e.status());
        assertEquals("sandbox_request_not_found", e.code());
        assertEquals(wf, e.workflowId());
    }

    @Test
    void waitTimeoutCarriesWorkflowIdAndHint() {
        fake.edit(f -> f.pendingCreate = 100000);
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node"),
                new CreateOptions().waitTimeout(Duration.ofMillis(60))));
        assertEquals(ReduException.WAIT_TIMEOUT, e.code());
        assertEquals(202, e.status());
        assertTrue(e.workflowId().startsWith("sandbox-create-"));
        assertTrue(e.hint().contains("Do not create another sandbox"), e.hint());
    }

    @Test
    void lostCreateAnswerIsNeverRepeated() {
        sbx.list(); // a kept-alive connection, the one the create goes out on
        fake.inject(Injection.on("POST", "^/v1/sandboxes$").dropAfter());
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node"),
                new CreateOptions().idempotencyKey("create-1")));
        assertEquals(ReduException.NETWORK_ERROR, e.code());
        assertEquals(0, e.status());
        assertEquals(1, fake.requestsTo("POST", "^/v1/sandboxes$").size());
        assertEquals(1, sbx.list().size());
    }

    @Test
    void createIdempotencyKeyIsSent() {
        sbx.create(CreateSandboxInput.of("ubuntu-node"), new CreateOptions().idempotencyKey("my-create-1"));
        assertEquals("my-create-1", fake.last().header("Idempotency-Key"));
    }

    @Test
    void createUnknownTemplate() {
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("windows-xp")));
        assertEquals(400, e.status());
        assertEquals("template_not_found", e.code());
        assertThrows(IllegalArgumentException.class, () -> sbx.create(CreateSandboxInput.of("")));
    }

    @Test
    void billingGatesAreReturnedAsTheyAre() {
        fake.inject(Injection.on("POST", "^/v1/sandboxes$")
                .respond(envelope(402, "payment_required", "Add a card to create sandboxes.")));
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node")));
        assertEquals(402, e.status());
        assertEquals("payment_required", e.code());
        fake.inject(Injection.on("POST", "^/v1/sandboxes$")
                .respond(envelope(402, "spend_cap_reached", "This key reached its monthly sandbox cap.")));
        assertEquals("spend_cap_reached", fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node"))).code());
        assertEquals(2, fake.requestsTo("POST", "^/v1/sandboxes$").size());
    }

    // ---- delete

    @Test
    void deleteSendsNoBody() {
        FakeRedu.FSandbox s = fake.addSandbox("proj-a", null);
        sbx.delete(s.id);
        assertEquals("DELETE", fake.last().method());
        assertEquals(0, fake.last().raw().length);
        assertTrue(fake.row(s.id).deleted);
    }

    @Test
    void deletePendingIsWaitedOn() {
        FakeRedu.FSandbox s = fake.addSandbox("proj-a", null);
        fake.edit(f -> f.pendingDelete = 2);
        sbx.delete(s.id);
        assertTrue(fake.row(s.id).deleted);
        assertEquals(3, fake.requestsTo("GET", "/requests/sandbox-delete-").size());
    }

    @Test
    void startDeleteThenWaitForRequest() {
        FakeRedu.FSandbox s = fake.addSandbox("proj-a", null);
        fake.edit(f -> f.pendingDelete = 1);
        Started<Void> d = sbx.startDelete(s.id);
        assertFalse(d.isDone());
        RequestState st = sbx.waitForRequest(d.pending().workflowId(), Duration.ofSeconds(5));
        assertTrue(st.done());
        assertEquals(RequestKind.DELETE, st.kind());
        assertTrue(fake.row(s.id).deleted);
        assertTrue(sbx.startDelete(fake.addSandbox("proj-a", null).id).isDone());
    }

    @Test
    void deleteMissingSandbox() {
        ReduException e = fails(() -> sbx.delete(UUID.randomUUID().toString()));
        assertEquals(404, e.status());
        assertEquals("sandbox_not_found", e.code());
    }

    // ---- public names

    @Test
    void addPublicName() throws Exception {
        FakeRedu.FSandbox s = fake.addSandbox("proj-a", x -> {
            x.isPublic = true;
            x.name = "web";
        });
        PublicName n = sbx.addPublicName(s.id, PublicNameInput.port(8000));
        assertEquals(json("{\"port\":8000}"), fake.last().body());
        assertEquals("web-8000-x1.redu.cloud", n.domain());
        assertEquals(8000, n.port());
        assertEquals("https://web-8000-x1.redu.cloud", n.url());
        Sandbox sb = sbx.get(s.id);
        assertEquals(n, sb.dns().get(0));
        assertEquals("203.0.113.20", sb.publicAddress());
        PublicName own = sbx.addPublicName(s.id, PublicNameInput.port(9000).domain("app.example.com"),
                new CreateOptions().idempotencyKey("name-1"));
        assertEquals("app.example.com", own.domain());
        assertEquals("name-1", fake.last().header("Idempotency-Key"));
    }

    @Test
    void publicNameRefusals() {
        FakeRedu.FSandbox priv = fake.addSandbox("proj-a", null);
        ReduException e = fails(() -> sbx.addPublicName(priv.id, PublicNameInput.port(8000)));
        assertEquals(409, e.status());
        assertEquals("sandbox_not_public", e.code());
        FakeRedu.FSandbox pub = fake.addSandbox("proj-a", x -> x.isPublic = true);
        sbx.addPublicName(pub.id, PublicNameInput.port(8000));
        assertEquals("port_already_named", fails(() -> sbx.addPublicName(pub.id, PublicNameInput.port(8000))).code());
        assertEquals("validation_error", fails(() -> sbx.addPublicName(pub.id, PublicNameInput.port(70000))).code());
    }

    @Test
    void addPublicNamePendingIsWaitedOn() {
        FakeRedu.FSandbox s = fake.addSandbox("proj-a", x -> x.isPublic = true);
        fake.edit(f -> f.pendingDnsAdd = 2);
        PublicName n = sbx.addPublicName(s.id, PublicNameInput.port(3000));
        assertEquals(3000, n.port());
        assertEquals(3, fake.requestsTo("GET", "/requests/sandbox-dns-add-").size());
    }

    @Test
    void removePublicName() {
        FakeRedu.FSandbox s = fake.addSandbox("proj-a", x -> x.isPublic = true);
        PublicName n = sbx.addPublicName(s.id, PublicNameInput.port(8000));
        sbx.removePublicName(s.id, n.id());
        assertTrue(sbx.get(s.id).dns().isEmpty());
        PublicName m = sbx.addPublicName(s.id, PublicNameInput.port(8001));
        fake.edit(f -> f.pendingDnsRemove = 1);
        sbx.removePublicName(s.id, m.id());
        assertTrue(sbx.get(s.id).dns().isEmpty());
        assertEquals("sandbox_dns_not_found", fails(() -> sbx.removePublicName(s.id, "99")).code());
    }

    @Test
    void nameOnDeletedSandboxCanBeRemoved() {
        FakeRedu.FSandbox s = fake.addSandbox("proj-a", x -> x.isPublic = true);
        PublicName n = sbx.addPublicName(s.id, PublicNameInput.port(8000));
        sbx.delete(s.id);
        sbx.removePublicName(s.id, n.id());
        assertTrue(fake.row(s.id).sb.dns.isEmpty());
    }
}
