package cloud.redu.sandbox;

import static cloud.redu.sandbox.FakeRedu.obj;
import static cloud.redu.sandbox.Support.client;
import static cloud.redu.sandbox.Support.envelope;
import static cloud.redu.sandbox.Support.fails;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cloud.redu.sandbox.FakeRedu.Injection;
import cloud.redu.sandbox.FakeRedu.Resp;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A create's size and private network, the live resize, and the audit log with its hash chain (20 Nov 2026). */
class ResizeAuditTest {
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

    /** tests' audit-chain.json: the service's own records, and texts hashed by Python's json module. */
    static JsonNode fixture() throws Exception {
        try (InputStream in = ResizeAuditTest.class.getResourceAsStream("/audit-chain.json")) {
            return FakeRedu.M.readTree(in);
        }
    }

    static List<String> records() throws Exception {
        List<String> out = new ArrayList<>();
        fixture().get("records").forEach(r -> out.add(r.textValue()));
        return out;
    }

    /** The service's records 1 to 15 (13 withheld, as redu answers it) and a forged guest record after them. */
    void addLog(String id) throws Exception {
        JsonNode f = fixture();
        List<Object> log = new ArrayList<>(records());
        log.set(12, FakeRedu.M.convertValue(f.get("withheld_13"), Map.class));
        log.add(f.get("forged").textValue());
        fake.audit(id, log);
    }

    JsonNode lastBody(String method, String path) {
        List<FakeRedu.Seen> s = fake.requestsTo(method, path);
        return s.get(s.size() - 1).body();
    }

    // ---- a create's size and network

    @Test
    void createSendsItsSizeAndNetworkAndEveryReadShowsThem() throws Exception {
        Sandbox s = sbx.create(CreateSandboxInput.of("ubuntu-node").vcpus(2).memoryMb(2048).diskGb(8)
                .networkId(FakeRedu.NETWORK_ID));
        assertEquals(FakeRedu.M.readTree("{\"template\":\"ubuntu-node\",\"vcpus\":2,\"memory_mb\":2048,\"disk_gb\":8,"
                + "\"network_id\":\"" + FakeRedu.NETWORK_ID + "\"}"), lastBody("POST", "^/v1/sandboxes$"));
        assertEquals(List.of(2, 2048, 8, FakeRedu.NETWORK_ID), List.of(s.vcpus(), s.memoryMb(), s.diskGb(), s.networkId()));
        Sandbox g = sbx.get(s.id());
        assertEquals(List.of(2, 2048, 8, FakeRedu.NETWORK_ID), List.of(g.vcpus(), g.memoryMb(), g.diskGb(), g.networkId()));
        Sandbox t = sbx.create(CreateSandboxInput.of("ubuntu-node"));
        assertEquals(FakeRedu.M.readTree("{\"template\":\"ubuntu-node\"}"), lastBody("POST", "^/v1/sandboxes$"));
        assertEquals(List.of(1, 1024, 4), List.of(t.vcpus(), t.memoryMb(), t.diskGb()));
        assertNull(t.networkId());
    }

    @Test
    void whatTheClientRefusesBeforeSending() {
        String snap = fake.addSnapshot("proj-a", s -> { }).id;
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> sbx.create(CreateSandboxInput.fromSnapshot(snap).vcpus(2)));
        assertTrue(e.getMessage().contains("snapshot's size"));
        e = assertThrows(IllegalArgumentException.class,
                () -> sbx.create(CreateSandboxInput.of("ubuntu-node").isPublic(true).networkId(FakeRedu.NETWORK_ID)));
        assertTrue(e.getMessage().contains("not both"));
        assertThrows(IllegalArgumentException.class, () -> sbx.create(CreateSandboxInput.of("ubuntu-node").networkId("")));
        assertEquals(0, fake.requestsTo("POST", "^/v1/sandboxes$").size());
    }

    @Test
    void theBoundsAreRedusToCheck() {
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").memoryMb(3000)));
        assertEquals("validation_error", e.code());
        assertEquals("memory_mb", e.details().get(0).get("path").get(0).asText());
        e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").networkId("33333333-3333-4333-8333-333333333333")));
        assertEquals(SandboxErrorCodes.NETWORK_NOT_FOUND, e.code());
        assertEquals(404, e.status());
        fake.inject(Injection.on("POST", "^/v1/sandboxes$").respond(envelope(400, "size_unsupported",
                "This template cannot be made at that size.")));
        assertEquals(SandboxErrorCodes.SIZE_UNSUPPORTED, fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node")
                .vcpus(4))).code());
    }

    // ---- resize

    @Test
    void aResizeAnswersTheSandboxAtItsNewSize() throws Exception {
        String id = fake.addSandbox("proj-a", s -> { }).id;
        ResizedSandbox r = sbx.resize(id, new ResizeInput().vcpus(2).memoryMb(2048));
        assertEquals(FakeRedu.M.readTree("{\"vcpus\":2,\"memory_mb\":2048}"), lastBody("POST", "/resize$"));
        assertEquals(List.of(id, 2, 2048), List.of(r.id(), r.vcpus(), r.memoryMb()));
        assertEquals(List.of(1, 1024, 2, 2048), List.of(r.from().vcpus(), r.from().memoryMb(), r.to().vcpus(), r.to().memoryMb()));
        assertEquals("GBP", r.price().currency());
        assertEquals(0.024, r.price().idlePerHour(), 1e-9);
        sbx.resize(id, new ResizeInput().memoryMb(4096));
        assertEquals(FakeRedu.M.readTree("{\"memory_mb\":4096}"), lastBody("POST", "/resize$"));
        assertEquals(4096, sbx.get(id).memoryMb());
    }

    @Test
    void whatTheClientRefusesBeforeSendingAResize() {
        String id = fake.addSandbox("proj-a", s -> { }).id;
        assertThrows(IllegalArgumentException.class, () -> sbx.resize(id, new ResizeInput()));
        assertThrows(IllegalArgumentException.class, () -> sbx.resize(id, null));
        assertThrows(IllegalArgumentException.class, () -> sbx.resize("", new ResizeInput().vcpus(2)));
        assertEquals(0, fake.requestsTo("POST", "/resize$").size());
        assertEquals("vcpus", fails(() -> sbx.resize(id, new ResizeInput().vcpus(5))).details().get(0).get("path").get(0)
                .asText());
    }

    @Test
    void a202IsFollowedThroughTheRequest() {
        String id = fake.addSandbox("proj-a", s -> { }).id;
        fake.edit(f -> f.pendingResize = 2);
        assertEquals(3, sbx.resize(id, new ResizeInput().vcpus(3)).vcpus());
        assertEquals(3, fake.requestsTo("GET", "^/v1/sandboxes/requests/sandbox-resize-" + id + "$").size());
        assertEquals(RequestKind.RESIZE, RequestKind.of("sandbox-resize-" + id));
        assertEquals(20, RequestKind.RESIZE.limit().toMinutes());

        fake.edit(f -> f.pendingResize = 1);
        Started<ResizedSandbox> s = sbx.startResize(id, new ResizeInput().vcpus(2));
        assertFalse(s.isDone());
        assertEquals("sandbox-resize-" + id, s.pending().workflowId());
        assertFalse(sbx.getRequest(s.pending().workflowId()).done());
        RequestState st = sbx.getRequest(s.pending().workflowId());
        assertTrue(st.done());
        assertEquals(RequestKind.RESIZE, st.kind());
        assertEquals(2, st.resized().to().vcpus());
    }

    @Test
    void resizeNotAvailableAndResizeBusy() {
        String id = fake.addSandbox("proj-a", s -> { }).id;
        fake.edit(f -> f.resizeOffered = false);
        ReduException e = fails(() -> sbx.resize(id, new ResizeInput().vcpus(2)));
        assertEquals(409, e.status());
        assertTrue(e.is(SandboxErrorCodes.RESIZE_NOT_AVAILABLE));
        fake.edit(f -> {
            f.resizeOffered = true;
            f.pendingResize = 5;
        });
        sbx.startResize(id, new ResizeInput().vcpus(2));
        e = fails(() -> sbx.resize(id, new ResizeInput().vcpus(3)));
        assertEquals(SandboxErrorCodes.RESIZE_BUSY, e.code());
        assertEquals("sandbox-resize-" + id, e.workflowId());
    }

    @Test
    void aLostOutcomeIsThrownAndNeverSentAgain() {
        String id = fake.addSandbox("proj-a", s -> { }).id;
        fake.inject(Injection.on("POST", "/resize$").respond(envelope(502, "resize_outcome_unknown",
                "The resize may not have finished: its answer was lost.")));
        assertEquals(SandboxErrorCodes.RESIZE_OUTCOME_UNKNOWN, fails(() -> sbx.resize(id, new ResizeInput().vcpus(2))).code());
        assertEquals(1, fake.requestsTo("POST", "/resize$").size());
    }

    @Test
    void theNewCodesAreRedusAnswers() {
        for (String c : List.of(SandboxErrorCodes.RESIZE_NOT_AVAILABLE, SandboxErrorCodes.RESIZE_OUT_OF_RANGE,
                SandboxErrorCodes.RESIZE_REFUSED, SandboxErrorCodes.RESIZE_FAILED, SandboxErrorCodes.RESIZE_INCOMPLETE,
                SandboxErrorCodes.RESIZE_OUTCOME_UNKNOWN, SandboxErrorCodes.RESIZE_LIMIT_REACHED,
                SandboxErrorCodes.RESIZE_BUSY, SandboxErrorCodes.SIZE_UNSUPPORTED, SandboxErrorCodes.NETWORK_NOT_FOUND,
                SandboxErrorCodes.NETWORK_UNUSABLE, SandboxErrorCodes.EVENT_LOG_UNREADABLE,
                SandboxErrorCodes.TOO_MANY_LOG_READS)) {
            assertTrue(Sandboxes.SANDBOX_ANSWER_CODES.contains(c), c);
        }
    }

    // ---- the audit log

    @Test
    void aPagePassesEachRecordOnAsItWasWritten() throws Exception {
        String id = fake.addSandbox("proj-a", s -> { }).id;
        addLog(id);
        JsonNode f = fixture();
        AuditLog page = sbx.auditLog(id);
        assertEquals(16, page.nextSince());
        assertFalse(page.more());
        List<Long> seqs = new ArrayList<>();
        page.events().forEach(e -> seqs.add(e.seq()));
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L, 12L, 13L, 14L, 15L, 16L), seqs);
        AuditEvent first = page.events().get(0);
        assertEquals(records().get(0), first.text());
        List<String> keys = new ArrayList<>();
        first.record().fieldNames().forEachRemaining(keys::add);
        assertEquals(List.of("seq", "t_ns", "mono_ns", "sandbox_id", "source", "kind", "trust", "data", "prev", "h"), keys);
        assertEquals(1794026871643201794L, first.tNs());
        assertEquals(List.of("shim.start", "engine", "host"), List.of(first.kind(), first.source(), first.trust()));
        assertEquals(AuditChain.GENESIS, first.prev());
        assertFalse(first.isWithheld());
        // numbers stay as written: past 2**53 exact, and a float a float
        JsonNode close = page.events().get(8).data();
        assertEquals(new BigInteger("9007199254740993"), close.get("bytes_down").bigIntegerValue());
        assertTrue(close.get("duration_ms").isFloatingPointNumber());
        AuditEvent w = page.events().get(12);
        assertTrue(w.isWithheld());
        assertEquals(List.of("not_json", "x.forged", "guest", f.get("withheld_13").get("at").asText()),
                List.of(w.withheld(), w.kind(), w.trust(), w.at()));
        assertEquals(395L, w.bytes());
        assertEquals(f.get("withheld_13").get("h").asText(), w.h());
        // a lone surrogate a program in the sandbox wrote is read, not refused
        AuditEvent forged = page.events().get(15);
        assertEquals(f.get("forged").asText(), forged.text());
        assertEquals("\ud800 \udfff", forged.data().get("argv").get(1).textValue());
        // toString shows no record's text or data
        assertFalse(page.events().get(5).toString().contains("argv"));
    }

    @Test
    void theChainOfTheWholeLogHolds() throws Exception {
        String id = fake.addSandbox("proj-a", s -> { }).id;
        addLog(id);
        AuditChain chain = new AuditChain();
        long next = sbx.readAuditLog(id, new AuditLogOptions().limit(4), chain::add);
        assertEquals(List.of(16L, 15L, 1L, 16L), List.of(chain.seq(), chain.checked(), chain.withheld(), next));
        Matcher m = Pattern.compile("\"h\": \"([0-9a-f]{64})\"\\}$").matcher(fixture().get("forged").asText());
        assertTrue(m.find());
        assertEquals(m.group(1), chain.h());
        List<String> sinces = new ArrayList<>();
        fake.requestsTo("GET", "/audit$").forEach(r -> sinces.add(r.query().getOrDefault("since", "0")));
        assertEquals(List.of("0", "4", "8", "12"), sinces);
        List<AuditEvent> page = sbx.auditLog(id).events();
        assertEquals(15, AuditChain.verify(page).checked());
        AuditChain tail = AuditChain.verify(page.subList(10, 16), 10, page.get(9).h());
        assertEquals(List.of(16L, 5L, 1L), List.of(tail.seq(), tail.checked(), tail.withheld()));
    }

    static List<AuditEvent> whole() throws Exception {
        List<AuditEvent> out = new ArrayList<>();
        List<String> r = records();
        for (int i = 0; i < r.size(); i++) {
            if (i != 12) {
                out.add(AuditEvent.of(r.get(i)));
            }
        }
        return out;
    }

    @Test
    void everyBreakIsFoundAtItsRecord() throws Exception {
        List<AuditEvent> events = whole();
        List<String> r = records();
        List<AuditEvent> changed = new ArrayList<>(events);
        changed.set(6, AuditEvent.of(r.get(6).replace("\"exit_code\": 0", "\"exit_code\": 1")));
        AuditChainException e = assertThrows(AuditChainException.class, () -> AuditChain.verify(changed));
        assertEquals(7, e.seq());
        assertEquals(AuditChainException.Reason.HASH, e.reason());
        List<AuditEvent> removed = new ArrayList<>(events.subList(0, 4));
        removed.addAll(events.subList(5, events.size()));
        e = assertThrows(AuditChainException.class, () -> AuditChain.verify(removed));
        assertEquals(List.of(6L, AuditChainException.Reason.SEQ), List.of(e.seq(), e.reason()));
        e = assertThrows(AuditChainException.class, () -> AuditChain.verify(events));
        assertEquals(List.of(14L, AuditChainException.Reason.SEQ), List.of(e.seq(), e.reason()));
        List<AuditEvent> other = new ArrayList<>(events.subList(0, 3));
        other.add(AuditEvent.of(r.get(3).replaceFirst("\"prev\": \"[0-9a-f]{64}\"", "\"prev\": \"" + "1".repeat(64) + "\"")));
        e = assertThrows(AuditChainException.class, () -> AuditChain.verify(other));
        assertEquals(List.of(4L, AuditChainException.Reason.PREV), List.of(e.seq(), e.reason()));
        e = assertThrows(AuditChainException.class, () -> AuditChain.verify(events.subList(1, 4)));
        assertEquals(List.of(2L, AuditChainException.Reason.SEQ), List.of(e.seq(), e.reason()));
        // nothing changes at a break: the chain goes on from the last record that held
        AuditChain chain = new AuditChain();
        events.subList(0, 3).forEach(chain::add);
        assertThrows(AuditChainException.class, () -> chain.add(events.get(4)));
        assertEquals(List.of(3L, 3L), List.of(chain.seq(), chain.checked()));
        assertEquals(4, chain.add(events.get(3)).seq());
    }

    @Test
    void aPageReadWithKindChecksEachRecordAlone() throws Exception {
        String id = fake.addSandbox("proj-a", s -> { }).id;
        addLog(id);
        AuditLog page = sbx.auditLog(id, new AuditLogOptions().kind("exec", "file"));
        List<FakeRedu.Seen> reads = fake.requestsTo("GET", "/audit$");
        assertEquals("exec,file", reads.get(reads.size() - 1).query().get("kind"));
        List<String> kinds = new ArrayList<>();
        page.events().forEach(e -> kinds.add(e.kind()));
        assertEquals(List.of("exec.request", "exec.result", "file.write", "file.read"), kinds);
        assertEquals(4, AuditChain.verifyEach(page.events()));
        assertThrows(AuditChainException.class, () -> AuditChain.verify(page.events()));
        assertEquals(2, sbx.auditLog(id, new AuditLogOptions().kind("vm.paused")).events().size());
        assertEquals("kind", fails(() -> sbx.auditLog(id, new AuditLogOptions().kind("Exec"))).details().get(0)
                .get("path").get(0).asText());
    }

    @Test
    void theHashIsPythonsForEveryVector() throws Exception {
        JsonNode f = fixture();
        int n = 0;
        for (JsonNode v : f.get("vectors")) {
            assertEquals(v.get("canonical").asText(), AuditChain.canonical(v.get("text").asText()));
            assertEquals(v.get("h").asText(), AuditChain.digest(v.get("text").asText()));
            n++;
        }
        assertTrue(n >= 9); // a known positive: the vectors were read
        for (JsonNode t : f.get("not_json")) {
            assertThrows(IllegalArgumentException.class, () -> AuditChain.canonical(t.asText()), t.asText());
        }
    }

    @Test
    void floatsAsPythonWritesThem() {
        Object[][] cases = {{0.1, "0.1"}, {12.0, "12.0"}, {1e16, "1e+16"}, {1e15, "1000000000000000.0"},
            {0.0001, "0.0001"}, {0.00001, "1e-05"}, {-2.5e-07, "-2.5e-07"}, {5e-324, "5e-324"}, {-0.0, "-0.0"},
            {1.7976931348623157e308, "1.7976931348623157e+308"}, {123456789.0, "123456789.0"},
            {Double.POSITIVE_INFINITY, "Infinity"}, {Double.MIN_NORMAL, "2.2250738585072014e-308"},
            {9.999999999999999e22, "1e+23"}, {2e-3, "0.002"}};
        for (Object[] c : cases) {
            assertEquals(c[1], AuditJson.pythonFloat((Double) c[0]));
        }
    }

    @Test
    void thePagesNeverAskTheSameSinceTwice() throws Exception {
        String id = fake.addSandbox("proj-a", s -> { }).id;
        String stuck = "{\"events\":[" + records().get(0) + "],\"next_since\":0,\"more\":true}";
        fake.inject(Injection.on("GET", "/audit$").times(10).respond(Resp.text(200, "application/json", stuck)));
        List<AuditEvent> got = new ArrayList<>();
        assertEquals(0, sbx.readAuditLog(id, got::add));
        assertEquals(1, got.size());
        assertEquals(1, fake.requestsTo("GET", "/audit$").size());
        fake.edit(f -> f.injections.clear());
        String other = fake.addSandbox("proj-a", s -> { }).id;
        assertEquals(7, sbx.readAuditLog(other, new AuditLogOptions().since(7), e -> got.add(e)));
    }

    @Test
    void aBusyReadIsAskedAgain() throws Exception {
        String id = fake.addSandbox("proj-a", s -> { }).id;
        addLog(id);
        fake.edit(f -> f.pendingAuditLog = 1);
        Resp busy = envelope(429, "too_many_log_reads", "Too many sandbox logs are being read at once.")
                .header("Retry-After", "0");
        fake.inject(Injection.on("GET", "/audit$").respond(busy));
        assertEquals(16, sbx.auditLog(id).events().size());
        assertEquals(3, fake.requestsTo("GET", "/audit$").size());
        fake.inject(Injection.on("GET", "/audit$").times(3).respond(busy));
        ReduException e = fails(() -> sbx.auditLog(id));
        assertEquals(SandboxErrorCodes.TOO_MANY_LOG_READS, e.code());
        assertEquals(0, e.retryAfter().orElseThrow().toMillis());
    }

    @Test
    void refusals() throws Exception {
        String id = fake.addSandbox("proj-a", s -> { }).id;
        fake.inject(Injection.on("GET", "/audit$").respond(envelope(502, "event_log_unreadable",
                "The sandbox's log cannot be read past this point.")));
        assertEquals(SandboxErrorCodes.EVENT_LOG_UNREADABLE, fails(() -> sbx.auditLog(id, new AuditLogOptions().since(3)))
                .code());
        assertEquals(1, fake.requestsTo("GET", "/audit$").size());
        assertEquals("sandbox_not_found", fails(() -> sbx.auditLog("00000000-0000-4000-8000-000000000000")).code());
        fake.inject(Injection.on("GET", "/audit$").respond(Resp.json(200, obj("events", List.of(1), "next_since", 1,
                "more", false))));
        assertEquals(ReduException.UNEXPECTED_ANSWER, fails(() -> sbx.auditLog(id)).code());
        assertThrows(IllegalArgumentException.class, () -> sbx.auditLog(id, new AuditLogOptions().since(-1)));
        assertThrows(IllegalArgumentException.class, () -> new AuditLogOptions().kind((String) null));
        fake.inject(Injection.on("GET", "/audit$").respond(Resp.text(200, "application/json",
                new String("{\"events\": [".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8))));
        assertEquals(ReduException.UNEXPECTED_ANSWER, fails(() -> sbx.auditLog(id)).code());
    }
}
