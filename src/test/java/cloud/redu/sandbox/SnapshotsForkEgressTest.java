package cloud.redu.sandbox;

import static cloud.redu.sandbox.FakeRedu.obj;
import static cloud.redu.sandbox.Support.client;
import static cloud.redu.sandbox.Support.envelope;
import static cloud.redu.sandbox.Support.fails;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cloud.redu.sandbox.FakeRedu.Injection;
import cloud.redu.sandbox.FakeRedu.Resp;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Snapshots, a create from a snapshot, forks, egress rules and the connection log. */
class SnapshotsForkEgressTest {
    /**
     * A wait that ends in seconds: a failure that redu answers as the request's outcome must end the wait at once, and
     * if a change ever read it again as a lost answer, the test fails with wait_timeout instead of polling for the
     * request's whole limit (40 minutes).
     */
    static final CreateOptions BOUNDED = new CreateOptions().waitTimeout(Duration.ofSeconds(3));

    FakeRedu fake;
    Sandboxes sbx;
    String id;

    @BeforeEach
    void start() throws Exception {
        fake = new FakeRedu();
        sbx = client(fake).sandboxes();
        id = fake.addSandbox("proj-a", s -> s.name = "web").id;
    }

    @AfterEach
    void stop() {
        fake.close();
    }

    static JsonNode json(String s) throws Exception {
        return FakeRedu.M.readTree(s);
    }

    // ---- snapshots: take

    @Test
    void takeSnapshot() throws Exception {
        SandboxSnapshot s = sbx.takeSnapshot(id, "before-upgrade");
        assertEquals(json("{\"name\":\"before-upgrade\"}"), fake.last().body());
        assertEquals("POST", fake.last().method());
        assertEquals("/v1/sandboxes/" + id + "/snapshots", fake.last().path());
        assertEquals("", fake.last().header("Idempotency-Key"));
        assertEquals("before-upgrade", s.name());
        assertEquals(id, s.sandboxId());
        assertEquals("ubuntu-node", s.template());
        assertEquals(SandboxSnapshot.AVAILABLE, s.status());
        assertTrue(s.isAvailable());
        assertEquals(1, s.vcpus());
        assertEquals(1024, s.memoryMb());
        assertEquals(4, s.diskGb());
        assertEquals(5_368_709_120L, s.sizeBytes()); // past an int
        assertNotNull(s.createdAt());

        SandboxSnapshot unnamed = sbx.takeSnapshot(id);
        assertEquals(0, fake.last().raw().length); // no name, no body
        assertNull(unnamed.name());
        assertNotEquals(s.id(), unnamed.id());
    }

    @Test
    void takeSnapshotSendsAGivenKey() {
        sbx.takeSnapshot(id, null, new CreateOptions().idempotencyKey("snap-1"));
        assertEquals("snap-1", fake.last().header("Idempotency-Key"));
    }

    @Test
    void takeSnapshotPendingIsFollowedAsACreateIs() {
        fake.edit(f -> f.pendingSnapshot = 2);
        SandboxSnapshot s = sbx.takeSnapshot(id, "slow");
        assertEquals("slow", s.name());
        assertEquals(3, fake.requestsTo("GET", "/requests/sandbox-snapshot-" + id + "$").size());

        fake.edit(f -> f.pendingSnapshot = 1);
        Started<SandboxSnapshot> started = sbx.startTakeSnapshot(id, null, null);
        assertFalse(started.isDone());
        assertEquals("sandbox-snapshot-" + id, started.pending().workflowId());
        assertEquals(RequestKind.TAKE_SNAPSHOT, RequestKind.of(started.pending().workflowId()));
        RequestState st = sbx.waitForRequest(started.pending().workflowId(), null);
        assertTrue(st.done());
        assertEquals(RequestKind.TAKE_SNAPSHOT, st.kind());
        assertNotNull(st.snapshot());
        assertNull(st.sandbox());
    }

    @Test
    void snapshotOutcomeUnknownIsNotNotTaken() {
        // After a 202, the take ends in outcome unknown: redu's own answer, so it is the outcome and is not read
        // again (a 503 without a code of redu's would be).
        fake.edit(f -> {
            f.pendingSnapshot = 1;
            f.nextSnapshotFailure = FakeRedu.SNAPSHOT_OUTCOME_UNKNOWN;
        });
        ReduException e = fails(() -> sbx.takeSnapshot(id, null, BOUNDED));
        assertEquals(503, e.status());
        assertTrue(e.is(SandboxErrorCodes.SNAPSHOT_OUTCOME_UNKNOWN));
        assertFalse(e.is(SandboxErrorCodes.SNAPSHOT_NOT_TAKEN));
        assertEquals("sandbox-snapshot-" + id, e.workflowId());
        assertEquals(2, fake.requestsTo("GET", "/requests/").size());
        assertEquals(1, fake.requestsTo("POST", "/snapshots$").size());

        fake.edit(f -> f.nextSnapshotFailure = FakeRedu.SNAPSHOT_NOT_TAKEN);
        ReduException n = fails(() -> sbx.takeSnapshot(id));
        assertEquals(503, n.status());
        assertEquals(SandboxErrorCodes.SNAPSHOT_NOT_TAKEN, n.code());
        assertEquals("It is safe to try again.", n.hint());
        assertEquals(2, fake.requestsTo("POST", "/snapshots$").size()); // never sent again by the client
    }

    @Test
    void aTakeThatEndsNotTakenAfterA202EndsTheWaitAtOnce() {
        // snapshot_not_taken after a 202 is how the take ended (nothing was kept): redu's own answer, so the wait ends
        // at once. Read again as a lost answer, it would end in wait_timeout, whose hint says the snapshot may still be
        // taken: the opposite of redu's answer. (The take above answers it directly, which no follow ever reads.)
        fake.edit(f -> {
            f.pendingSnapshot = 1;
            f.nextSnapshotFailure = FakeRedu.SNAPSHOT_NOT_TAKEN;
        });
        ReduException e = fails(() -> sbx.takeSnapshot(id, null, BOUNDED));
        assertEquals(503, e.status());
        assertEquals(SandboxErrorCodes.SNAPSHOT_NOT_TAKEN, e.code());
        assertEquals("sandbox-snapshot-" + id, e.workflowId());
        assertEquals(2, fake.requestsTo("GET", "/requests/").size());
        assertEquals(1, fake.requestsTo("POST", "/snapshots$").size());
    }

    @Test
    void everyCodeOfSnapshotsAndForksIsAnAnswerOfRedus() throws Exception {
        // A 5xx that carries one of these is redu's answer about the request, never a lost answer that is read again.
        List<String> codes = new ArrayList<>();
        for (java.lang.reflect.Field f : SandboxErrorCodes.class.getFields()) {
            codes.add((String) f.get(null));
        }
        // snapshots and forks 13; a create's size and network, a resize, the logs 13; a change of egress rules 7;
        // volumes at create 8; a lifecycle and the caps 7; template builds 8; secrets 7; SSH and the terminals 11; a
        // sandbox with no end 2; the free sandbox 7
        assertEquals(83, codes.size());
        for (String code : codes) {
            assertTrue(Sandboxes.SANDBOX_ANSWER_CODES.contains(code), code);
            assertFalse(Sandboxes.isNoAnswer(ReduException.builder(503, code, "redu's answer").build()), code);
        }
        // a proxy's 503 is not one (the known negative)
        assertTrue(Sandboxes.isNoAnswer(ReduException.builder(503, "service_unavailable", "a proxy's page").build()));
    }

    @Test
    void takeSnapshotRefusals() {
        fake.edit(f -> f.nextSnapshotFailure = FakeRedu.SNAPSHOT_SANDBOX_BUSY);
        ReduException busy = fails(() -> sbx.takeSnapshot(id));
        assertEquals(409, busy.status());
        assertEquals(SandboxErrorCodes.SANDBOX_BUSY_FOR_SNAPSHOT, busy.code());

        sbx.suspend(id);
        assertEquals(SandboxErrorCodes.SNAPSHOT_NOT_POSSIBLE, fails(() -> sbx.takeSnapshot(id)).code());
        sbx.resume(id);

        fake.edit(f -> f.snapshotLimit = 1);
        sbx.takeSnapshot(id);
        ReduException limit = fails(() -> sbx.takeSnapshot(id));
        assertEquals(409, limit.status());
        assertEquals(SandboxErrorCodes.SNAPSHOT_LIMIT_REACHED, limit.code());

        assertEquals("sandbox_not_found", fails(() -> sbx.takeSnapshot(UUID.randomUUID().toString())).code());
        assertThrows(IllegalArgumentException.class, () -> sbx.takeSnapshot(""));
    }

    @Test
    void oneTakeAtATimePerSandbox() {
        fake.edit(f -> f.pendingSnapshot = 3);
        Started<SandboxSnapshot> first = sbx.startTakeSnapshot(id, null, null);
        ReduException e = fails(() -> sbx.takeSnapshot(id));
        assertEquals(409, e.status());
        assertEquals(SandboxErrorCodes.SNAPSHOT_IN_PROGRESS, e.code());
        assertNotNull(sbx.waitForRequest(first.pending().workflowId(), null).snapshot());
    }

    @Test
    void aTakeWhoseAnswerIsLostIsNotSentAgain() {
        sbx.list(); // a kept-alive connection, the one the take goes out on
        fake.inject(Injection.on("POST", "/snapshots$").dropAfter());
        ReduException e = fails(() -> sbx.takeSnapshot(id, "once"));
        assertEquals(ReduException.NETWORK_ERROR, e.code());
        assertEquals(1, fake.requestsTo("POST", "/snapshots$").size());
        assertEquals(1, sbx.listSnapshots().size()); // it was taken: the answer alone was lost
    }

    @Test
    void aRateLimitedTakeIsSentAgainWithItsKey() {
        // redu's rate limits answer before any route runs, so the take was not started: sent again, same key.
        fake.inject(Injection.on("POST", "/snapshots$").respond(envelope(429, "rate_limited", "Slow down.")
                .header("Retry-After", "0")));
        sbx.takeSnapshot(id, null, new CreateOptions().idempotencyKey("snap-2"));
        List<FakeRedu.Seen> posts = fake.requestsTo("POST", "/snapshots$");
        assertEquals(2, posts.size());
        assertEquals("snap-2", posts.get(0).header("Idempotency-Key"));
        assertEquals("snap-2", posts.get(1).header("Idempotency-Key"));
        assertEquals(1, sbx.listSnapshots().size());
    }

    @Test
    void aHeldRequestReadIsWaitedFor() {
        // redu holds GET /v1/sandboxes/requests/{id} up to 10 s while the request runs; the client's request timeout
        // (120 s by default, 10 s in these tests) must outlast that hold, or every read would be cut.
        assertTrue(ReduClient.DEFAULT_REQUEST_TIMEOUT.compareTo(Duration.ofSeconds(30)) >= 0);
        fake.edit(f -> f.pendingSnapshot = 1);
        fake.inject(Injection.on("GET", "/requests/").delay(1500));
        assertNotNull(sbx.takeSnapshot(id).id());
        assertEquals(2, fake.requestsTo("GET", "/requests/").size());
    }

    // ---- snapshots: list, get, delete

    @Test
    void listAndGetSnapshots() {
        SandboxSnapshot a = sbx.takeSnapshot(id, "a");
        SandboxSnapshot b = sbx.takeSnapshot(id, "b");
        fake.addSnapshot("proj-b", null); // another account's
        List<SandboxSnapshot> l = sbx.listSnapshots();
        assertEquals(List.of(a, b), l); // oldest first
        assertEquals(b, sbx.getSnapshot(b.id()));
        assertEquals("/v1/sandboxes/snapshots/" + b.id(), fake.last().path());
        ReduException nf = fails(() -> sbx.getSnapshot(UUID.randomUUID().toString()));
        assertEquals(404, nf.status());
        assertEquals(SandboxErrorCodes.SNAPSHOT_NOT_FOUND, nf.code());
        assertEquals("validation_error", fails(() -> sbx.getSnapshot("not-a-uuid")).code());
        assertThrows(IllegalArgumentException.class, () -> sbx.getSnapshot(""));
    }

    @Test
    void listSnapshotsPendingIsAskedAgain() {
        fake.edit(f -> f.pendingSnapshotList = 2);
        assertEquals(0, sbx.listSnapshots().size());
        assertEquals(3, fake.requestsTo("GET", "^/v1/sandboxes/snapshots$").size());
    }

    @Test
    void deleteSnapshot() {
        SandboxSnapshot s = sbx.takeSnapshot(id);
        sbx.deleteSnapshot(s.id());
        assertEquals("DELETE", fake.last().method());
        assertEquals(0, fake.last().raw().length);
        assertTrue(sbx.listSnapshots().isEmpty());
        assertEquals(SandboxErrorCodes.SNAPSHOT_NOT_FOUND, fails(() -> sbx.deleteSnapshot(s.id())).code());
    }

    @Test
    void deleteSnapshotPendingIsFollowed() {
        SandboxSnapshot s = sbx.takeSnapshot(id);
        fake.edit(f -> f.pendingSnapshotDelete = 2);
        Started<Void> d = sbx.startDeleteSnapshot(s.id());
        assertFalse(d.isDone());
        assertTrue(d.pending().workflowId().startsWith("sandbox-snapshot-delete-" + s.id() + "-"));
        assertEquals(RequestKind.DELETE_SNAPSHOT, RequestKind.of(d.pending().workflowId()));
        ReduException e = fails(() -> sbx.deleteSnapshot(s.id())); // another delete holds it
        assertEquals(409, e.status());
        assertEquals(SandboxErrorCodes.SNAPSHOT_DELETING, e.code());
        RequestState st = sbx.waitForRequest(d.pending().workflowId(), null);
        assertTrue(st.done());
        assertEquals(RequestKind.DELETE_SNAPSHOT, st.kind());
        assertNull(fake.snapshot(s.id()));

        SandboxSnapshot t = sbx.takeSnapshot(id);
        fake.edit(f -> f.pendingSnapshotDelete = 1);
        sbx.deleteSnapshot(t.id());
        assertNull(fake.snapshot(t.id()));
    }

    @Test
    void requestKindsOfSnapshotsAndForks() {
        String u = "11111111-2222-4333-8444-555555555555";
        assertEquals(RequestKind.TAKE_SNAPSHOT, RequestKind.of("sandbox-snapshot-" + u));
        assertEquals(RequestKind.TAKE_SNAPSHOT, RequestKind.of("SANDBOX-SNAPSHOT-" + u.toUpperCase()));
        assertEquals(RequestKind.DELETE_SNAPSHOT, RequestKind.of("sandbox-snapshot-delete-" + u + "-" + u));
        assertEquals(RequestKind.FORK, RequestKind.of("sandbox-fork-" + u));
        assertNull(RequestKind.of("sandbox-snapshot-get-" + u + "-" + u)); // a read's id, never followed
        assertNull(RequestKind.of("sandbox-snapshots-proj-a-" + u));
        assertEquals(40, RequestKind.TAKE_SNAPSHOT.limit().toMinutes());
        assertEquals(30, RequestKind.DELETE_SNAPSHOT.limit().toMinutes());
        assertEquals(45, RequestKind.FORK.limit().toMinutes());
    }

    // ---- a create from a snapshot

    @Test
    void createFromSnapshot() throws Exception {
        SandboxSnapshot s = sbx.takeSnapshot(id);
        Sandbox sb = sbx.create(CreateSandboxInput.fromSnapshot(s.id()).name("again").timeoutS(600));
        assertEquals(json("{\"snapshot\":\"" + s.id() + "\",\"name\":\"again\",\"timeout_s\":600}"),
                fake.last().body());
        assertEquals(s.id(), sb.fromSnapshot());
        assertEquals("ubuntu-node", sb.template());
        assertNull(sb.forkedFrom());
        assertNull(CreateSandboxInput.fromSnapshot(s.id()).template());
        assertEquals("ubuntu-node", CreateSandboxInput.of("ubuntu-node").template());
        assertNull(CreateSandboxInput.of("ubuntu-node").snapshot());
        assertThrows(IllegalArgumentException.class, () -> sbx.create(CreateSandboxInput.fromSnapshot("")));
        assertThrows(NullPointerException.class, () -> CreateSandboxInput.fromSnapshot(null));
    }

    @Test
    void createFromSnapshotRefusals() {
        ReduException nf = fails(() -> sbx.create(CreateSandboxInput.fromSnapshot(UUID.randomUUID().toString())));
        assertEquals(404, nf.status());
        assertEquals(SandboxErrorCodes.SNAPSHOT_NOT_FOUND, nf.code());

        FakeRedu.FSnapshot creating = fake.addSnapshot("proj-a", x -> x.status = SandboxSnapshot.CREATING);
        ReduException un = fails(() -> sbx.create(CreateSandboxInput.fromSnapshot(creating.id)));
        assertEquals(409, un.status());
        assertEquals(SandboxErrorCodes.SNAPSHOT_UNAVAILABLE, un.code());

        FakeRedu.FSnapshot ok = fake.addSnapshot("proj-a", null);
        fake.edit(f -> {
            f.pendingCreate = 1;
            f.nextCreateFailure = FakeRedu.SNAPSHOT_SERVER_UNAVAILABLE;
        });
        ReduException down = fails(() -> sbx.create(CreateSandboxInput.fromSnapshot(ok.id), BOUNDED));
        assertEquals(503, down.status());
        assertEquals(SandboxErrorCodes.SNAPSHOT_SERVER_UNAVAILABLE, down.code());
        assertTrue(down.workflowId().startsWith("sandbox-create-"));
        assertEquals(2, fake.requestsTo("GET", "/requests/").size()); // redu's own answer: not read again

        assertEquals("validation_error",
                fails(() -> sbx.create(CreateSandboxInput.fromSnapshot("not-a-uuid"))).code());
    }

    // ---- fork

    @Test
    void forkWithEveryDefault() {
        FakeRedu.FSandbox pub = fake.addSandbox("proj-a", s -> s.isPublic = true);
        Sandbox copy = sbx.fork(pub.id);
        assertEquals("POST", fake.last().method());
        assertEquals("/v1/sandboxes/" + pub.id + "/fork", fake.last().path());
        assertEquals(0, fake.last().raw().length); // no field, no body
        assertEquals("", fake.last().header("Idempotency-Key"));
        assertNotEquals(pub.id, copy.id());
        assertEquals(pub.id, copy.forkedFrom());
        assertNull(copy.fromSnapshot());
        assertTrue(copy.isPublic());
        assertEquals("running", copy.status());
        Sandbox plain = sbx.fork(id, new ForkInput());
        assertNull(plain.name());
        assertFalse(plain.isPublic());
        assertEquals(0, fake.last().raw().length);
    }

    @Test
    void forkSendsItsFields() throws Exception {
        fake.edit(f -> f.spendCaps = true);
        Sandbox copy = sbx.fork(id, new ForkInput().name("try-2").timeoutS(600).env(Map.of("A", "1")).maxSpend(1.5),
                new CreateOptions().idempotencyKey("fork-1"));
        assertEquals(json("{\"name\":\"try-2\",\"timeout_s\":600,\"env\":{\"A\":\"1\"},\"max_spend\":1.5}"),
                fake.last().body());
        assertEquals("fork-1", fake.last().header("Idempotency-Key"));
        assertEquals("try-2", copy.name());
        assertEquals(1.5, copy.maxSpend());
        assertEquals(id, copy.forkedFrom());
        assertEquals("validation_error", fails(() -> sbx.fork(id, new ForkInput().timeoutS(5))).code());
    }

    @Test
    void forkPendingIsFollowed() {
        fake.edit(f -> f.pendingFork = 2);
        Sandbox copy = sbx.fork(id);
        assertEquals(id, copy.forkedFrom());
        assertEquals(3, fake.requestsTo("GET", "/requests/sandbox-fork-").size());

        fake.edit(f -> f.pendingFork = 1);
        Started<Sandbox> s = sbx.startFork(id, null, null);
        assertFalse(s.isDone());
        assertEquals(RequestKind.FORK, RequestKind.of(s.pending().workflowId()));
        RequestState st = sbx.waitForRequest(s.pending().workflowId(), null);
        assertEquals(RequestKind.FORK, st.kind());
        assertEquals(id, st.sandbox().forkedFrom());
    }

    @Test
    void forkRefusals() {
        fake.edit(f -> f.nextForkFailure = FakeRedu.FORK_NOT_NOW);
        ReduException notNow = fails(() -> sbx.fork(id));
        assertEquals(409, notNow.status());
        assertEquals(SandboxErrorCodes.FORK_NOT_NOW, notNow.code());

        fake.edit(f -> f.nextForkFailure = FakeRedu.FORK_UNSUPPORTED);
        assertEquals(SandboxErrorCodes.FORK_UNSUPPORTED, fails(() -> sbx.fork(id)).code());

        fake.edit(f -> {
            f.pendingFork = 1;
            f.nextForkFailure = FakeRedu.FORK_NO_ROOM;
        });
        ReduException room = fails(() -> sbx.fork(id, null, BOUNDED));
        assertEquals(503, room.status());
        assertEquals(SandboxErrorCodes.FORK_NO_ROOM, room.code());
        assertTrue(room.workflowId().startsWith("sandbox-fork-"));
        assertEquals(2, fake.requestsTo("GET", "/requests/").size()); // redu's own answer: not read again

        fake.edit(f -> f.rows.get(id).deleting = true);
        assertEquals("sandbox_not_running", fails(() -> sbx.fork(id)).code());
        assertEquals("sandbox_not_found", fails(() -> sbx.fork(UUID.randomUUID().toString())).code());
        assertEquals(1, sbx.list().size()); // no refusal made a copy
    }

    @Test
    void aForkWhoseAnswerIsLostIsNotSentAgain() {
        sbx.list();
        fake.inject(Injection.on("POST", "/fork$").dropAfter());
        ReduException e = fails(() -> sbx.fork(id, null, new CreateOptions().idempotencyKey("fork-2")));
        assertEquals(ReduException.NETWORK_ERROR, e.code());
        assertEquals(1, fake.requestsTo("POST", "/fork$").size());
        assertEquals(2, sbx.list().size()); // the copy was made: the answer alone was lost
    }

    @Test
    void forkWaitTimeoutSaysNotToForkAgain() {
        fake.edit(f -> f.pendingFork = 100000);
        ReduException e = fails(() -> sbx.fork(id, null, new CreateOptions().waitTimeout(Duration.ofMillis(60))));
        assertEquals(ReduException.WAIT_TIMEOUT, e.code());
        assertTrue(e.hint().contains("Do not fork the sandbox again"), e.hint());
        fake.edit(f -> f.pendingSnapshot = 100000);
        CreateOptions brief = new CreateOptions().waitTimeout(Duration.ofMillis(60));
        ReduException t = fails(() -> sbx.takeSnapshot(id, null, brief));
        assertEquals(ReduException.WAIT_TIMEOUT, t.code());
        assertTrue(t.hint().contains("list the snapshots before taking another"), t.hint());
    }

    // ---- egress rules

    @Test
    void createWithEgressRules() throws Exception {
        EgressPolicy egress = EgressPolicy.denyByDefault()
                .rule(EgressRule.allowHosts("pypi.org", "*.pythonhosted.org").onPorts(443))
                .rule(EgressRule.allowCidrs("198.51.100.0/24").onPortRange(8000, 8999))
                .rule(EgressRule.denyPorts(25, 465));
        Sandbox sb = sbx.create(CreateSandboxInput.of("ubuntu-node").egress(egress));
        assertEquals(json("{\"template\":\"ubuntu-node\",\"egress\":{\"default_action\":\"deny\",\"rules\":["
                + "{\"action\":\"allow\",\"hosts\":[\"pypi.org\",\"*.pythonhosted.org\"],\"ports\":[443]},"
                + "{\"action\":\"allow\",\"cidrs\":[\"198.51.100.0/24\"],\"ports\":[\"8000-8999\"]},"
                + "{\"action\":\"deny\",\"ports\":[25,465]}]}}"), fake.last().body());
        SandboxEgress e = sb.egress();
        assertEquals(EgressRule.DENY, e.defaultAction());
        assertFalse(e.allowsAll());
        assertNotNull(e.updatedAt());
        assertEquals(3, e.rules().size());
        assertEquals(egress.rules(), e.rules()); // read back as written: ports 443 and "8000-8999" alike
        assertEquals(List.of("443"), e.rules().get(0).ports());
        assertEquals(List.of("8000-8999"), e.rules().get(1).ports());
        assertEquals(List.of(), e.rules().get(1).hosts());
        assertEquals(e, sbx.get(sb.id()).egress());

        // the same rules for another sandbox, from the first one's view
        sbx.create(CreateSandboxInput.of("ubuntu-node").egress(EgressPolicy.of(e)));
        assertEquals(fake.requestsTo("POST", "^/v1/sandboxes$").get(0).body(), fake.last().body());
    }

    @Test
    void aSandboxWithoutRulesAllowsEverything() {
        Sandbox sb = sbx.get(id);
        assertTrue(sb.egress().allowsAll());
        assertEquals(EgressRule.ALLOW, sb.egress().defaultAction());
        assertNull(sb.egress().updatedAt());
        assertNull(sb.fromSnapshot());
        assertNull(sb.forkedFrom());
        fake.edit(f -> f.egressRules = false); // an API from before egress rules
        assertNull(sbx.get(id).egress());
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node")
                .egress(EgressPolicy.allowByDefault())));
        assertEquals("validation_error", e.code());
        assertTrue(e.reduMessage().contains("egress"), e.reduMessage());
    }

    @Test
    void egressRefusedAsWritten() {
        ReduException both = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").egress(EgressPolicy
                .allowByDefault().rule(new EgressRule(EgressRule.DENY, List.of("a.example.com"), List.of("192.0.2.0/24"),
                        null)))));
        assertEquals(400, both.status());
        assertEquals("validation_error", both.code());
        assertEquals("A rule gives hosts or cidrs, not both: write two rules", both.reduMessage());
        ReduException range = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").egress(EgressPolicy
                .denyByDefault().rule(EgressRule.allowPorts().onPortRange(9000, 8000)))));
        assertEquals("validation_error", range.code());
    }

    @Test
    void aForkKeepsItsOriginalsRules() {
        Sandbox sb = sbx.create(CreateSandboxInput.of("ubuntu-node").egress(EgressPolicy.denyByDefault()
                .rule(EgressRule.allowHosts("github.com"))));
        Sandbox copy = sbx.fork(sb.id());
        assertEquals(sb.egress(), copy.egress());
    }

    // ---- the connection log

    static Map<String, Object> connect(String host, int port) {
        return obj("type", "connect", "at", "2026-11-20T10:00:00.000Z", "host", host, "claimed_host", null,
                "address", "151.101.0.223", "requested_address", null, "port", port, "protocol", "tls");
    }

    @Test
    void egressLogPage() throws Exception {
        fake.log(id,
                connect("pypi.org", 443),
                obj("type", "denied", "at", null, "connect_seq", 1, "rule", 2),
                obj("type", "closed", "at", null, "connect_seq", 1, "bytes_out", 512, "bytes_in", 6_000_000_000L,
                        "duration_ms", 12.5),
                obj("type", "failed", "at", null, "connect_seq", 1),
                obj("type", "denied", "at", null, "connect_seq", 1, "rule", "default"),
                obj("type", "refused", "at", null, "reason", "too_fast", "counts",
                        obj("too_many_open", 0, "too_fast", 3, "local_address", 0), "address", "192.0.2.1", "port", 80));
        EgressLog page = sbx.egressLog(id);
        assertEquals(Map.of(), fake.last().query()); // since 0 and redu's own limit: neither is sent
        assertEquals(6, page.events().size());
        assertEquals(6, page.nextSince());
        assertFalse(page.more());
        EgressEvent c = page.events().get(0);
        assertEquals(EgressEvent.CONNECT, c.type());
        assertEquals(1, c.seq());
        assertEquals("pypi.org", c.host());
        assertEquals(443, c.port());
        assertEquals("tls", c.protocol());
        assertEquals("151.101.0.223", c.address());
        assertNull(c.claimedHost());
        assertNull(c.connectSeq());
        EgressEvent d = page.events().get(1);
        assertEquals(EgressEvent.DENIED, d.type());
        assertEquals("2", d.rule());
        assertEquals(1L, d.connectSeq());
        EgressEvent closed = page.events().get(2);
        assertEquals(512L, closed.bytesOut());
        assertEquals(6_000_000_000L, closed.bytesIn());
        assertEquals(12.5, closed.durationMs());
        assertEquals(EgressEvent.FAILED, page.events().get(3).type());
        assertEquals(EgressEvent.RULE_DEFAULT, page.events().get(4).rule());
        EgressEvent r = page.events().get(5);
        assertEquals(EgressEvent.REFUSED, r.type());
        assertEquals(EgressEvent.TOO_FAST, r.reason());
        assertEquals(3L, r.counts().get(EgressEvent.TOO_FAST));
        assertEquals(80, r.port());

        EgressLog next = sbx.egressLog(id, 4, 1);
        assertEquals(Map.of("since", "4", "limit", "1"), fake.last().query());
        assertEquals(1, next.events().size());
        assertEquals(5, next.events().get(0).seq());
        assertEquals(5, next.nextSince());
        assertTrue(next.more());
    }

    @Test
    void egressLogRefusals() {
        int before = fake.seenCount();
        assertThrows(IllegalArgumentException.class, () -> sbx.egressLog(id, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> sbx.egressLog(id, 0, -1));
        assertThrows(IllegalArgumentException.class,
                () -> sbx.readEgressLog(id, new EgressLogOptions().since(-1), e -> { }));
        assertEquals(before, fake.seenCount());
        assertEquals("validation_error", fails(() -> sbx.egressLog(id, 0, 501)).code());
        assertEquals("sandbox_not_found", fails(() -> sbx.egressLog(UUID.randomUUID().toString())).code());
    }

    @Test
    void egressLogPendingIsAskedAgain() {
        fake.log(id, connect("pypi.org", 443));
        fake.edit(f -> f.pendingEgressLog = 2);
        assertEquals(1, sbx.egressLog(id).events().size());
        assertEquals(3, fake.requestsTo("GET", "/egress/log$").size());
    }

    @Test
    void readEgressLogFollowsPagesToTheEnd() {
        for (int i = 0; i < 5; i++) {
            fake.log(id, connect("h" + i + ".example.com", 443));
        }
        List<String> hosts = new ArrayList<>();
        long next = sbx.readEgressLog(id, new EgressLogOptions().limit(2), e -> hosts.add(e.host()));
        assertEquals(List.of("h0.example.com", "h1.example.com", "h2.example.com", "h3.example.com",
                "h4.example.com"), hosts);
        assertEquals(5, next);
        List<FakeRedu.Seen> reads = fake.requestsTo("GET", "/egress/log$");
        assertEquals(3, reads.size()); // 2, 2, and the last 1 with more false
        assertEquals("2", reads.get(0).query().get("limit"));
        assertEquals("4", reads.get(2).query().get("since"));

        // later: only what came after
        fake.log(id, connect("late.example.com", 443));
        List<String> late = new ArrayList<>();
        assertEquals(6, sbx.readEgressLog(id, new EgressLogOptions().since(next), e -> late.add(e.host())));
        assertEquals(List.of("late.example.com"), late);
        // nothing new: one read, and the same since back
        assertEquals(6, sbx.readEgressLog(id, new EgressLogOptions().since(6), e -> late.add("never")));
        assertEquals(1, late.size());
    }

    @Test
    void anEmptyPageWithMoreReadsOn() {
        // A read scans a bounded number of records: when all of them are a command's, the page is empty, more is
        // true and next_since has moved on. That is not the end of the log.
        fake.edit(f -> f.egressScan = 3);
        fake.log(id, null, null, null, null, null, null, null, connect("after.example.com", 443));
        List<EgressEvent> got = new ArrayList<>();
        long next = sbx.readEgressLog(id, got::add);
        assertEquals(1, got.size());
        assertEquals(8, got.get(0).seq());
        assertEquals(8, next);
        assertEquals(3, fake.requestsTo("GET", "/egress/log$").size());
    }

    @Test
    void readEgressLogNeverAsksTheSameSinceTwice() {
        // An answer whose next_since does not move past the since asked for, with more true, would ask the same page
        // forever: it ends the read instead, and an event at or before the since asked for is never handed on.
        Map<String, Object> stuck = obj("events", List.of(obj("type", "connect", "seq", 7, "host", "old.example.com")),
                "next_since", 7, "more", true);
        fake.inject(Injection.on("GET", "/egress/log$").times(100).respond(Resp.json(200, stuck)));
        List<EgressEvent> got = new ArrayList<>();
        long next = sbx.readEgressLog(id, new EgressLogOptions().since(3), got::add);
        assertEquals(7, next);
        assertEquals(1, got.size()); // seq 7 once, from the page asked from 3
        List<FakeRedu.Seen> reads = fake.requestsTo("GET", "/egress/log$");
        assertEquals(2, reads.size());
        assertEquals("3", reads.get(0).query().get("since"));
        assertEquals("7", reads.get(1).query().get("since"));

        fake.edit(f -> f.injections.clear());
        fake.inject(Injection.on("GET", "/egress/log$").times(100)
                .respond(Resp.json(200, obj("events", List.of(), "next_since", 2, "more", true))));
        assertEquals(9, sbx.readEgressLog(id, new EgressLogOptions().since(9), e -> got.add(e)));
        assertEquals(3, fake.requestsTo("GET", "/egress/log$").size()); // a next_since that goes back ends it too
    }

    @Test
    void readEgressLogStopsAtWhatFnThrows() {
        fake.log(id, connect("a.example.com", 443), connect("b.example.com", 443));
        RuntimeException stop = new IllegalStateException("enough");
        assertEquals(stop, assertThrows(IllegalStateException.class, () -> sbx.readEgressLog(id, e -> {
            throw stop;
        })));
    }
}
