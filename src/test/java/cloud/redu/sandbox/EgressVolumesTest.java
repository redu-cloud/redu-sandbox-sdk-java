package cloud.redu.sandbox;

import static cloud.redu.sandbox.Support.client;
import static cloud.redu.sandbox.Support.envelope;
import static cloud.redu.sandbox.Support.fails;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cloud.redu.sandbox.FakeRedu.Injection;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A change of a running sandbox's egress rules, volumes at create, each sandbox's own resize range, and the storage
 * prices of templates and snapshots (20 and 21 Nov 2026).
 */
class EgressVolumesTest {
    static final String EGRESS = "^/v1/sandboxes/[0-9a-f-]{36}/egress$";
    static final String CREATE = "^/v1/sandboxes$";
    static final String V1 = "6a0e3c43-0d7e-4b8e-9b1f-2a6f5f1b9c01";
    static final String V2 = "6a0e3c43-0d7e-4b8e-9b1f-2a6f5f1b9c02";

    FakeRedu fake;
    Sandboxes sbx;
    String id;

    @BeforeEach
    void start() throws Exception {
        fake = new FakeRedu();
        sbx = client(fake).sandboxes();
        id = fake.addSandbox("proj-a", s -> { }).id;
    }

    @AfterEach
    void stop() {
        fake.close();
    }

    static EgressPolicy policy() {
        return EgressPolicy.denyByDefault().rule(EgressRule.allowHosts("pypi.org").onPorts(443));
    }

    JsonNode lastBody(String method, String path) {
        List<FakeRedu.Seen> s = fake.requestsTo(method, path);
        return s.get(s.size() - 1).body();
    }

    // ---- a change of egress rules

    @Test
    void aChangeReplacesTheRulesAndEveryReadShowsThem() throws Exception {
        fake.edit(f -> f.connectionsClosed = 3);
        EgressChange ch = sbx.changeEgress(id, policy());
        assertEquals(FakeRedu.M.readTree("{\"default_action\":\"deny\",\"rules\":[{\"action\":\"allow\",\"hosts\":[\"pypi.org\"],"
                + "\"ports\":[443]}]}"), lastBody("PUT", EGRESS));
        assertEquals(List.of(id, "deny", 1, 3), List.of(ch.id(), ch.egress().defaultAction(), ch.egress().rules().size(),
                ch.connectionsClosed()));
        assertNotNull(ch.egress().updatedAt());
        SandboxEgress g = sbx.get(id).egress();
        assertEquals("deny", g.defaultAction());
        assertEquals(List.of("pypi.org"), g.rules().get(0).hosts());
        // allowByDefault with no rules removes every rule
        ch = sbx.changeEgress(id, EgressPolicy.allowByDefault());
        assertEquals(FakeRedu.M.readTree("{\"default_action\":\"allow\",\"rules\":[]}"), lastBody("PUT", EGRESS));
        assertTrue(ch.egress().allowsAll());
        assertTrue(sbx.get(id).egress().allowsAll());
        // a sandbox's rules, read, can be sent back
        String other = fake.addSandbox("proj-a", s -> { }).id;
        sbx.changeEgress(other, policy());
        sbx.changeEgress(id, EgressPolicy.of(sbx.get(other).egress()));
        assertEquals("deny", sbx.get(id).egress().defaultAction());
    }

    @Test
    void whatTheClientRefusesBeforeSendingAndWhatReduRefuses() {
        assertThrows(IllegalArgumentException.class, () -> sbx.changeEgress(id, null));
        assertThrows(IllegalArgumentException.class, () -> sbx.changeEgress("", policy()));
        assertEquals(0, fake.requestsTo("PUT", EGRESS).size());
        // the body is the policy itself: a field's path has no "egress" in front
        fake.inject(Injection.on("PUT", EGRESS).respond(envelope(400, "egress_rules_refused",
                "These egress rules were refused as written. Nothing changed.")));
        ReduException e = fails(() -> sbx.changeEgress(id, policy()));
        assertEquals(List.of(400, SandboxErrorCodes.EGRESS_RULES_REFUSED), List.of(e.status(), e.code()));
        assertEquals("allow", sbx.get(id).egress().defaultAction());
    }

    @Test
    void a202IsFollowedThroughTheRequest() {
        fake.edit(f -> f.pendingEgress = 2);
        assertEquals("deny", sbx.changeEgress(id, policy()).egress().defaultAction());
        assertEquals(3, fake.requestsTo("GET", "^/v1/sandboxes/requests/sandbox-egress-rules-" + id + "$").size());
        assertEquals(1, fake.requestsTo("PUT", EGRESS).size());
        assertEquals(RequestKind.CHANGE_EGRESS, RequestKind.of("sandbox-egress-rules-" + id));
        assertEquals(15, RequestKind.CHANGE_EGRESS.limit().toMinutes());

        fake.edit(f -> f.pendingEgress = 1);
        Started<EgressChange> s = sbx.startChangeEgress(id, policy());
        assertFalse(s.isDone());
        assertEquals("sandbox-egress-rules-" + id, s.pending().workflowId());
        assertFalse(sbx.getRequest(s.pending().workflowId()).done());
        RequestState st = sbx.getRequest(s.pending().workflowId());
        assertTrue(st.done());
        assertEquals(RequestKind.CHANGE_EGRESS, st.kind());
        assertEquals("deny", st.egress().egress().defaultAction());
        assertNull(st.sandbox());
    }

    @Test
    void egressChangeUnavailableAndBusy() {
        fake.edit(f -> f.egressChangeOffered = false);
        ReduException e = fails(() -> sbx.changeEgress(id, policy()));
        assertEquals(409, e.status());
        assertTrue(e.is(SandboxErrorCodes.EGRESS_CHANGE_UNAVAILABLE));
        assertTrue(e.hint().contains("create a sandbox with them"));
        // after a 202, the failure is how the request ended, with its workflow id
        fake.edit(f -> f.pendingEgress = 1);
        e = fails(() -> sbx.changeEgress(id, policy()));
        assertEquals(List.of(SandboxErrorCodes.EGRESS_CHANGE_UNAVAILABLE, "sandbox-egress-rules-" + id),
                List.of(e.code(), e.workflowId()));
        fake.edit(f -> {
            f.egressChangeOffered = true;
            f.pendingEgress = 5;
        });
        sbx.startChangeEgress(id, policy());
        e = fails(() -> sbx.changeEgress(id, EgressPolicy.allowByDefault()));
        assertEquals(List.of(SandboxErrorCodes.EGRESS_CHANGE_BUSY, "sandbox-egress-rules-" + id), List.of(e.code(), e.workflowId()));
    }

    @Test
    void aLostOutcomeIsThrownAndNeverSentAgain() {
        fake.inject(Injection.on("PUT", EGRESS).respond(envelope(502, "egress_change_outcome_unknown",
                "The egress rules may have been changed, but the answer was lost.")));
        assertEquals(SandboxErrorCodes.EGRESS_CHANGE_OUTCOME_UNKNOWN, fails(() -> sbx.changeEgress(id, policy())).code());
        assertEquals(1, fake.requestsTo("PUT", EGRESS).size());
        // no answer at all is not sent again either
        fake.inject(Injection.on("PUT", EGRESS).drop());
        assertEquals(ReduException.NETWORK_ERROR, fails(() -> sbx.changeEgress(id, policy())).code());
        assertEquals(2, fake.requestsTo("PUT", EGRESS).size());
    }

    @Test
    void aSuspendedAnUnknownAndAnotherAccountsSandbox() {
        String suspended = fake.addSandbox("proj-a", s -> s.status = "suspended").id;
        assertEquals("sandbox_suspended", fails(() -> sbx.changeEgress(suspended, policy())).code());
        ReduException e = fails(() -> sbx.changeEgress("00000000-0000-4000-8000-000000000000", policy()));
        assertEquals(List.of(404, "sandbox_not_found"), List.of(e.status(), e.code()));
        String theirs = fake.addSandbox("proj-b", s -> { }).id;
        assertEquals(404, fails(() -> sbx.changeEgress(theirs, policy())).status());
    }

    @Test
    void theNewCodesAreRedusAnswers() {
        for (String c : List.of(SandboxErrorCodes.EGRESS_CHANGE_UNAVAILABLE, SandboxErrorCodes.EGRESS_CHANGE_UNSUPPORTED,
                SandboxErrorCodes.EGRESS_CHANGE_BUSY, SandboxErrorCodes.EGRESS_CHANGE_OUTCOME_UNKNOWN,
                SandboxErrorCodes.EGRESS_NOT_FILTERED, SandboxErrorCodes.EGRESS_RULES_REFUSED,
                SandboxErrorCodes.SANDBOX_CHANGING, SandboxErrorCodes.VOLUME_NOT_FOUND, SandboxErrorCodes.VOLUME_IN_USE,
                SandboxErrorCodes.VOLUME_NOT_AVAILABLE, SandboxErrorCodes.VOLUME_UNSUPPORTED,
                SandboxErrorCodes.TOO_MANY_VOLUMES, SandboxErrorCodes.VOLUMES_UNAVAILABLE,
                SandboxErrorCodes.VOLUME_ATTACH_FAILED, SandboxErrorCodes.SANDBOX_HAS_VOLUMES)) {
            assertTrue(Sandboxes.SANDBOX_ANSWER_CODES.contains(c), c);
        }
    }

    // ---- volumes at create

    static List<List<String>> vols(Sandbox sb) {
        return sb.volumes().stream().map(v -> List.of(v.volumeId(), v.mountPath(), v.status())).toList();
    }

    @Test
    void aCreateSendsItsVolumesAndEveryReadShowsThem() throws Exception {
        Sandbox sb = sbx.create(CreateSandboxInput.of("ubuntu-node").volumes(VolumeMount.of(V1).mountPath("/work"),
                VolumeMount.of(V2)));
        assertEquals(FakeRedu.M.readTree("[{\"id\":\"" + V1 + "\",\"mount_path\":\"/work\"},{\"id\":\"" + V2 + "\"}]"),
                lastBody("POST", CREATE).get("volumes"));
        List<List<String>> want = List.of(List.of(V1, "/work", "attached"), List.of(V2, "/mnt/volumes/" + V2, "attached"));
        assertEquals(want, vols(sb));
        assertEquals(want, vols(sbx.get(sb.id())));
        // none: nothing sent, and an empty list
        Sandbox t = sbx.create(CreateSandboxInput.of("ubuntu-node"));
        assertFalse(lastBody("POST", CREATE).has("volumes"));
        assertEquals(List.of(), t.volumes());
        // format is sent only when set
        sbx.create(CreateSandboxInput.of("ubuntu-node").volumes(VolumeMount.of(V1).format(false)));
        assertEquals(FakeRedu.M.readTree("[{\"id\":\"" + V1 + "\",\"format\":false}]"), lastBody("POST", CREATE).get("volumes"));
    }

    @Test
    void whatTheClientRefusesBeforeSendingAVolume() {
        String snap = fake.addSnapshot("proj-a", s -> { }).id;
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> sbx.create(CreateSandboxInput.fromSnapshot(snap).volumes(VolumeMount.of(V1))));
        assertTrue(e.getMessage().contains("from a template"));
        assertThrows(IllegalArgumentException.class, () -> VolumeMount.of(""));
        assertThrows(IllegalArgumentException.class, () -> CreateSandboxInput.of("ubuntu-node").volumes(VolumeMount.of(V1), null));
        assertEquals(0, fake.requestsTo("POST", CREATE).size());
    }

    @Test
    void theVolumeBoundsAndRefusalsAreRedus() {
        assertEquals(2, Sandboxes.VOLUMES_MAX);
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").volumes(VolumeMount.of(V1),
                VolumeMount.of(V2), VolumeMount.of("6a0e3c43-0d7e-4b8e-9b1f-2a6f5f1b9c03"))));
        assertEquals("validation_error", e.code());
        assertEquals("[\"volumes\"]", e.details().get(0).get("path").toString());
        e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").volumes(VolumeMount.of(V1), VolumeMount.of(V1.toUpperCase()))));
        assertEquals("[\"volumes\",1,\"id\"]", e.details().get(0).get("path").toString());
        e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").volumes(VolumeMount.of(FakeRedu.MISSING_VOLUME))));
        assertEquals(List.of(404, SandboxErrorCodes.VOLUME_NOT_FOUND), List.of(e.status(), e.code()));
        e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").volumes(VolumeMount.of(FakeRedu.BUSY_VOLUME))));
        assertEquals(List.of(409, SandboxErrorCodes.VOLUME_IN_USE), List.of(e.status(), e.code()));
        fake.edit(f -> f.volumesOffered = false);
        e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").volumes(VolumeMount.of(V1))));
        assertEquals(List.of(409, SandboxErrorCodes.VOLUMES_UNAVAILABLE), List.of(e.status(), e.code()));
        fake.inject(Injection.on("POST", CREATE).respond(envelope(502, "volume_attach_failed",
                "The volumes could not be attached to the new sandbox, so no sandbox was made.")));
        e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").volumes(VolumeMount.of(V1))));
        assertEquals(List.of(502, SandboxErrorCodes.VOLUME_ATTACH_FAILED), List.of(e.status(), e.code()));
        assertEquals(6, fake.requestsTo("POST", CREATE).size());
    }

    // ---- resize range and prices

    @Test
    void everyReadShowsTheSandboxsOwnResizeRange() {
        Sandbox sb = sbx.create(CreateSandboxInput.of("ubuntu-node").memoryMb(1024));
        SandboxResizeRange r = sb.resizeRange();
        assertEquals(new SandboxResizeRange(1, 4, 256, 4096, 2), r);
        assertEquals(r, sbx.get(sb.id()).resizeRange());
        assertTrue(r.allows(2, 2048));
        assertTrue(r.allows(null, 258));
        assertFalse(r.allows(null, 257));
        assertFalse(r.allows(5, null));
        assertFalse(r.allows(null, 8192));
        // a resize answers it too, and one outside it is redu's to refuse
        assertEquals(r, sbx.resize(sb.id(), new ResizeInput().vcpus(2)).sandbox().resizeRange());
        assertEquals(SandboxErrorCodes.RESIZE_OUT_OF_RANGE, fails(() -> sbx.resize(sb.id(), new ResizeInput().memoryMb(8192))).code());
    }

    @Test
    void anExplicitNullRangeReadsNull() throws Exception {
        // null: the sandbox service reports that this sandbox cannot be resized; absent: it reported nothing
        String fixed = fake.addSandbox("proj-a", s -> s.resizeRangeNull = true).id;
        assertTrue(fake.row(fixed).sb.view().containsKey("resize_range")); // answered as null
        assertNull(sbx.get(fixed).resizeRange());
        assertNull(Json.MAPPER.readValue("{\"id\":\"x\",\"resize_range\":null}", Sandbox.class).resizeRange());
    }

    @Test
    void noRangeOrAPartialOneIsNull() throws Exception {
        assertNull(sbx.get(id).resizeRange());
        String part = "{\"id\":\"x\",\"resize_range\":{\"min_vcpus\":1,\"max_vcpus\":4,\"min_memory_mb\":256,\"max_memory_mb\":4096";
        assertNull(Json.MAPPER.readValue(part + "}}", Sandbox.class).resizeRange());
        assertNull(Json.MAPPER.readValue(part + ",\"memory_step_mb\":2.5}}", Sandbox.class).resizeRange());
        assertEquals(2, Json.MAPPER.readValue(part + ",\"memory_step_mb\":2}}", Sandbox.class).resizeRange().memoryStepMb());
    }

    @Test
    void aTemplatesPriceShowsWhatAPausedOrSuspendedSandboxCosts() throws Exception {
        fake.edit(f -> f.spendCaps = true);
        SandboxPrice p = sbx.templates().get(0).price();
        assertEquals(List.of(0.07, 0.000096, 0.07), List.of(p.storagePerGbMonth(), p.pausedOrSuspendedPerHour(),
                p.pausedOrSuspendedPerMonth()));
        // an API from before storage was priced: null
        SandboxPrice old = Json.MAPPER.readValue("{\"currency\":\"GBP\",\"cpu_per_vcpu_hour_busy\":0.038}", SandboxPrice.class);
        assertNull(old.storagePerGbMonth());
        assertNull(old.pausedOrSuspendedPerMonth());
    }

    @Test
    void aSnapshotCarriesItsPrice() throws Exception {
        SandboxSnapshot snap = sbx.takeSnapshot(id);
        assertEquals("GBP", snap.price().currency());
        assertEquals(0.07, snap.price().perGbMonth(), 1e-12);
        assertEquals(0.35, snap.price().perMonth(), 1e-12);
        assertEquals(0.35, sbx.listSnapshots().get(0).price().perMonth(), 1e-12);
        assertEquals(0.35, sbx.getSnapshot(snap.id()).price().perMonth(), 1e-12);
        SandboxSnapshot unknown = Json.MAPPER.readValue(
                "{\"id\":\"s\",\"price\":{\"currency\":\"GBP\",\"per_gb_month\":0.07,\"per_month\":null}}", SandboxSnapshot.class);
        assertNull(unknown.price().perMonth());
        assertNull(Json.MAPPER.readValue("{\"id\":\"s\"}", SandboxSnapshot.class).price());
    }
}
