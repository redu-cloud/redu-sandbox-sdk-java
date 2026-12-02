package cloud.redu.sandbox;

import static cloud.redu.sandbox.FakeRedu.obj;
import static cloud.redu.sandbox.Support.client;
import static cloud.redu.sandbox.Support.fails;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The API of 1 Dec 2026: a sandbox with no end (timeout_s 0 at a create or an extend), the account's own longest life,
 * the free sandbox, and the limits that say them. The client caps no lifetime and refuses no 0: redu does.
 */
class NoEndFreeSandboxTest {
    /** A volume of proj-a's, as the README's example names one. */
    static final String VOLUME = "6a0e3c43-0d7e-4b8e-9b1f-2a6f5f1b9c01";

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

    /** The one issue of a validation_error: its path's first field. */
    static String issueField(ReduException e) {
        assertEquals("validation_error", e.code(), e.getMessage());
        JsonNode d = e.details();
        assertNotNull(d, "a validation error carries its issues");
        return d.path(0).path("path").path(0).asText();
    }

    // ---- no end at a create

    @Test
    void createWithNoEndSendsZeroAndEveryReadShowsNoEnd() throws Exception {
        assertEquals(0, Sandboxes.NO_END);
        fake.edit(f -> f.maxLifetimeDays = 0);
        Sandbox sb = sbx.create(CreateSandboxInput.of("ubuntu-node").timeoutS(Sandboxes.NO_END));
        assertEquals(FakeRedu.M.readTree("{\"template\":\"ubuntu-node\",\"timeout_s\":0}"), fake.last().body());
        assertNull(sb.expiresAt());
        assertNull(sb.maxExpiresAt());
        Sandbox read = sbx.get(sb.id());
        assertNull(read.expiresAt());
        assertNull(read.maxExpiresAt());
        assertTrue(sbx.list().stream().anyMatch(x -> x.id().equals(sb.id()) && x.expiresAt() == null));
        SandboxLifecycle l = sbx.getLifecycle(sb.id());
        assertNull(l.expiresAt());
        assertNull(l.maxExpiresAt());
        assertNull(sbx.pause(sb.id()).expiresAt());
        assertNull(sbx.resume(sb.id()).expiresAt());
    }

    @Test
    void aCreateWithNoEndThatRedusRefusesIsSentAndRefusedByRedu() {
        // the platform does not offer it: an issue on timeout_s, and the request was sent
        ReduException off = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").timeoutS(Sandboxes.NO_END)));
        assertEquals(400, off.status());
        assertEquals("timeout_s", issueField(off));
        assertTrue(off.reduMessage().contains("no end"), off.reduMessage());
        assertEquals(1, fake.requestsTo("POST", "^/v1/sandboxes$").size());
        // offered, but the account has no card: its own code (a paid create, so not the free sandbox)
        fake.edit(f -> {
            f.maxLifetimeDays = 0;
            f.noCard.add("proj-a");
        });
        ReduException card = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").free(false)
                .timeoutS(Sandboxes.NO_END)));
        assertEquals(403, card.status());
        assertTrue(card.is(SandboxErrorCodes.NO_END_NEEDS_CARD));
        assertEquals("no_end_needs_card", SandboxErrorCodes.NO_END_NEEDS_CARD);
        // with a card, but with volumes: never no end
        fake.edit(f -> f.noCard.clear());
        ReduException vols = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").timeoutS(Sandboxes.NO_END)
                .volumes(VolumeMount.of(VOLUME))));
        assertEquals("timeout_s", issueField(vols));
        assertTrue(vols.reduMessage().contains("volumes"), vols.reduMessage());
        assertEquals(3, fake.requestsTo("POST", "^/v1/sandboxes$").size());
        assertTrue(sbx.list().isEmpty());
    }

    @Test
    void noEndUnavailableIsRedusAnswerAtOnceAndTheCreateIsNotSentAgain() {
        fake.edit(f -> {
            f.maxLifetimeDays = 0;
            f.noEndUnavailable = true;
        });
        ReduException now = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").timeoutS(Sandboxes.NO_END)));
        assertEquals(503, now.status());
        assertTrue(now.is(SandboxErrorCodes.NO_END_UNAVAILABLE));
        assertEquals(1, fake.requestsTo("POST", "^/v1/sandboxes$").size());
        // at the end of a request that answered 202: one read that runs, one that ends it, never a wait to the end
        fake.edit(f -> {
            f.noEndUnavailable = true;
            f.pendingCreate = 1;
        });
        ReduException later = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").timeoutS(Sandboxes.NO_END)));
        assertEquals(503, later.status());
        assertEquals(SandboxErrorCodes.NO_END_UNAVAILABLE, later.code());
        assertTrue(later.workflowId().startsWith("sandbox-create-"), later.workflowId());
        assertEquals(2, fake.requestsTo("GET", "^/v1/sandboxes/requests/sandbox-create-").size());
        assertEquals(2, fake.requestsTo("POST", "^/v1/sandboxes$").size());
        assertTrue(sbx.list().isEmpty());
    }

    @Test
    void everyNewCodeIsOneOfRedusAnswersSoA5xxWithItIsNotALostAnswer() {
        List<String> codes = List.of(SandboxErrorCodes.NO_END_NEEDS_CARD, SandboxErrorCodes.NO_END_UNAVAILABLE,
                SandboxErrorCodes.FREE_SANDBOX_OPTIONS, SandboxErrorCodes.FREE_SANDBOX_MCP_ONLY,
                SandboxErrorCodes.FREE_SANDBOX_EXISTS, SandboxErrorCodes.FREE_SANDBOX_CREATING,
                SandboxErrorCodes.FREE_SANDBOX_HOURS_USED, SandboxErrorCodes.FREE_SANDBOX_SIZE,
                SandboxErrorCodes.FREE_SANDBOX_UNAVAILABLE);
        assertEquals(List.of("no_end_needs_card", "no_end_unavailable", "free_sandbox_options", "free_sandbox_mcp_only",
                "free_sandbox_exists", "free_sandbox_creating", "free_sandbox_hours_used", "free_sandbox_size",
                "free_sandbox_unavailable"), codes);
        for (String c : codes) {
            assertTrue(Sandboxes.SANDBOX_ANSWER_CODES.contains(c), c);
        }
        assertFalse(Sandboxes.isNoAnswer(ReduException.builder(503, SandboxErrorCodes.NO_END_UNAVAILABLE, "m").build()));
        // a known positive: a 503 without one of redu's codes is still no answer about the request
        assertTrue(Sandboxes.isNoAnswer(ReduException.builder(503, "service_unavailable", "m").build()));
    }

    // ---- the account's own longest life: the client caps none

    @Test
    void finiteLifetimesAreSentAsGivenAndRefusedOnlyByRedu() {
        fake.edit(f -> f.maxLifetimeDays = 365);
        Sandbox year = sbx.create(CreateSandboxInput.of("ubuntu-node").timeoutS(31536000));
        assertEquals(31536000, fake.last().body().path("timeout_s").asInt());
        assertEquals(Instant.parse(year.createdAt()).plusSeconds(31536000).toString(), year.expiresAt());
        String hour = fake.addSandbox("proj-a", null).id;
        ExtendedSandbox x = sbx.extend(hour, 31536000 - 3600);
        assertEquals(31536000 - 3600, fake.last().body().path("timeout_s").asInt());
        assertTrue(x.extended());
        assertFalse(x.capped());
        // an account with no card is held to 30 days, by redu
        fake.edit(f -> f.noCard.add("proj-a"));
        ReduException over = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").free(false).timeoutS(2592001)));
        assertEquals("timeout_s", issueField(over));
        assertTrue(over.reduMessage().contains("no card"), over.reduMessage());
        assertEquals(2592001, fake.last().body().path("timeout_s").asInt());
        ReduException forkOver = fails(() -> sbx.fork(year.id(), new ForkInput().timeoutS(2592001)));
        assertEquals("timeout_s", issueField(forkOver));
        assertEquals(1, fake.requestsTo("POST", "/fork$").size());
    }

    @Test
    void aForkAndALifecycleChangeStayFiniteAndRedusSaysSo() {
        fake.edit(f -> f.maxLifetimeDays = 0);
        String id = fake.addSandbox("proj-a", null).id;
        ReduException fork = fails(() -> sbx.fork(id, new ForkInput().timeoutS(Sandboxes.NO_END)));
        assertEquals("timeout_s", issueField(fork));
        assertEquals(0, fake.last().body().path("timeout_s").asInt());
        ReduException life = fails(() -> sbx.setLifecycle(id, new LifecycleInput().timeoutS(Sandboxes.NO_END)));
        assertEquals("timeout_s", issueField(life));
        assertEquals(0, fake.last().body().path("timeout_s").asInt());
    }

    // ---- no end at an extend

    @Test
    void extendWithNoEndTakesTheEndAwayAndALaterExtendKeepsIt() throws Exception {
        fake.edit(f -> f.maxLifetimeDays = 0);
        FakeRedu.FSandbox s = fake.addSandbox("proj-a", null);
        String before = s.expiresAt.toString();
        ExtendedSandbox x = sbx.extend(s.id, Sandboxes.NO_END);
        assertEquals(FakeRedu.M.readTree("{\"timeout_s\":0}"), fake.last().body());
        assertNull(x.expiresAt());
        assertNull(x.maxExpiresAt());
        assertEquals(before, x.previousExpiresAt());
        assertTrue(x.extended());
        assertFalse(x.capped());
        ExtendedSandbox again = sbx.extend(s.id, 7200);
        assertNull(again.expiresAt());
        assertNull(again.previousExpiresAt());
        assertFalse(again.extended());
        assertFalse(again.capped());
        // a lifecycle change keeps it too
        LifecycleChanged lc = sbx.setLifecycle(s.id, new LifecycleInput().timeoutS(7200));
        assertNull(lc.lifecycle().expiresAt());
        assertNull(lc.changed().expiresAt().from());
        assertNull(lc.changed().expiresAt().to());
        assertFalse(lc.changed().expiresAt().extended());
    }

    @Test
    void extendWithNoEndRefusedForNoCardVolumesOrWhereItIsNotOffered() {
        String id = fake.addSandbox("proj-a", null).id;
        assertEquals("timeout_s", issueField(fails(() -> sbx.extend(id, Sandboxes.NO_END))));
        fake.edit(f -> {
            f.maxLifetimeDays = 0;
            f.noCard.add("proj-a");
        });
        ReduException card = fails(() -> sbx.extend(id, Sandboxes.NO_END));
        assertEquals(403, card.status());
        assertEquals(SandboxErrorCodes.NO_END_NEEDS_CARD, card.code());
        fake.edit(f -> f.noCard.clear());
        String withVolume = fake.addSandbox("proj-a", x -> x.volumes = List.of(obj("volume_id", VOLUME,
                "mount_path", "/work", "status", "attached"))).id;
        ReduException vols = fails(() -> sbx.extend(withVolume, Sandboxes.NO_END));
        assertEquals("timeout_s", issueField(vols));
        assertEquals(3, fake.requestsTo("POST", "/extend$").size());
        assertNotNull(sbx.get(id).expiresAt());
    }

    @Test
    void extendWithNoEndThatEndsInNoEndUnavailableIsThrownAtOnce() {
        fake.edit(f -> {
            f.maxLifetimeDays = 0;
            f.noEndUnavailable = true;
            f.pendingExtend = 1;
        });
        String id = fake.addSandbox("proj-a", null).id;
        ReduException e = fails(() -> sbx.extend(id, Sandboxes.NO_END));
        assertEquals(503, e.status());
        assertEquals(SandboxErrorCodes.NO_END_UNAVAILABLE, e.code());
        assertEquals(2, fake.requestsTo("GET", "^/v1/sandboxes/requests/sandbox-extend-").size());
        assertNotNull(sbx.get(id).expiresAt()); // it keeps the end it had
    }

    // ---- the free sandbox

    @Test
    void freeIsSentOnlyWhenGiven() {
        sbx.create(CreateSandboxInput.of("ubuntu-node"));
        assertFalse(fake.last().body().has("free"));
        Sandbox paid = sbx.create(CreateSandboxInput.of("ubuntu-node").free(false));
        assertFalse(fake.last().body().path("free").asBoolean(true));
        assertTrue(fake.last().body().get("free").isBoolean());
        assertFalse(paid.free());
    }

    @Test
    void theFreeSandboxIsCreatedThroughTheMcpOnly() {
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").free(true)));
        assertEquals(403, e.status());
        assertTrue(e.is(SandboxErrorCodes.FREE_SANDBOX_MCP_ONLY));
        assertTrue(fake.last().body().get("free").asBoolean());
        // an account with no card asks for its free sandbox unless it says free(false)
        fake.edit(f -> f.noCard.add("proj-a"));
        assertEquals(SandboxErrorCodes.FREE_SANDBOX_MCP_ONLY,
                fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node"))).code());
        // options it does not take come first
        ReduException opts = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").free(true).isPublic(true)));
        assertEquals(403, opts.status());
        assertEquals(SandboxErrorCodes.FREE_SANDBOX_OPTIONS, opts.code());
        assertTrue(sbx.list().isEmpty());
    }

    @Test
    void throughTheMcpTheFreeSandboxIsMadeOnceAndReadsFree() {
        fake.edit(f -> f.viaMcp = true);
        Sandbox free = sbx.create(CreateSandboxInput.of("ubuntu-node").free(true));
        assertTrue(free.free());
        assertEquals(1, free.vcpus());
        assertEquals(1024, free.memoryMb());
        assertTrue(sbx.get(free.id()).free());
        ReduException exists = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").free(true)));
        assertEquals(403, exists.status());
        assertEquals(SandboxErrorCodes.FREE_SANDBOX_EXISTS, exists.code());
        assertTrue(exists.hint().contains(free.id()), exists.hint());
        assertEquals(free.id(), sbx.limits().freeSandbox().sandboxId());
        sbx.delete(free.id());
        // its hours used: none until the next month
        fake.edit(f -> f.freeSeconds.put("proj-a", 50 * 3600.0));
        ReduException hours = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").free(true)));
        assertEquals(402, hours.status());
        assertEquals(SandboxErrorCodes.FREE_SANDBOX_HOURS_USED, hours.code());
    }

    @Test
    void aSecondFreeCreateWhileTheFirstRunsIsFreeSandboxCreating() {
        fake.edit(f -> {
            f.viaMcp = true;
            f.pendingCreate = 2;
        });
        Started<Sandbox> first = sbx.startCreate(CreateSandboxInput.of("ubuntu-node").free(true), null);
        assertFalse(first.isDone());
        ReduException creating = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").free(true)));
        assertEquals(409, creating.status());
        assertEquals(SandboxErrorCodes.FREE_SANDBOX_CREATING, creating.code());
        assertTrue(creating.hint().contains(first.pending().workflowId()), creating.hint());
        Sandbox made = sbx.waitForRequest(first.pending().workflowId(), null).sandbox();
        assertTrue(made.free());
    }

    @Test
    void theFreeSandboxNeverHasNoEndAndLivesAtMostThirtyDays() {
        // a platform that offers no end, to an account with a card: still never for the free sandbox
        fake.edit(f -> {
            f.maxLifetimeDays = 0;
            f.viaMcp = true;
        });
        ReduException atCreate = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").free(true)
                .timeoutS(Sandboxes.NO_END)));
        assertEquals(403, atCreate.status());
        assertEquals(SandboxErrorCodes.FREE_SANDBOX_OPTIONS, atCreate.code());
        assertTrue(atCreate.reduMessage().contains("no end"), atCreate.reduMessage());
        assertEquals(0, fake.last().body().path("timeout_s").asInt()); // sent as given: redu refuses it
        FakeRedu.FSandbox free = fake.addSandbox("proj-a", s -> {
            s.free = true;
            s.createdAt = Instant.now().minusSeconds(86400);
            s.expiresAt = Instant.now().plusSeconds(3600);
        });
        ReduException atExtend = fails(() -> sbx.extend(free.id, Sandboxes.NO_END));
        assertEquals(403, atExtend.status());
        assertEquals(SandboxErrorCodes.FREE_SANDBOX_OPTIONS, atExtend.code());
        assertEquals(free.expiresAt.toString(), sbx.get(free.id).expiresAt()); // nothing changed
        // a finite lifetime past its 30 days is a validation issue on timeout_s, from redu
        ReduException longer = fails(() -> sbx.extend(free.id, 2592001));
        assertEquals("timeout_s", issueField(longer));
        assertTrue(longer.reduMessage().contains("free sandbox"), longer.reduMessage());
        // one within them is cut at 30 days after its create, though the platform has no longest life
        ExtendedSandbox x = sbx.extend(free.id, 2592000);
        assertTrue(x.capped());
        assertTrue(x.extended());
        assertEquals(Instant.parse(x.sandbox().createdAt()).plusSeconds(2592000).toString(), x.expiresAt());
        assertNull(x.maxExpiresAt());
        assertTrue(x.sandbox().free());
        // a paid sandbox of the same account may have no end
        Sandbox paid = sbx.create(CreateSandboxInput.of("ubuntu-node").free(false).timeoutS(Sandboxes.NO_END));
        assertNull(paid.expiresAt());
        assertFalse(paid.free());
    }

    @Test
    void theFreeSandboxTakesNoMaxSpendAndKeepsItsSize() {
        FakeRedu.FSandbox free = fake.addSandbox("proj-a", s -> s.free = true);
        ReduException cap = fails(() -> sbx.setLifecycle(free.id, new LifecycleInput().maxSpend(5.0)));
        assertEquals(403, cap.status());
        assertEquals(SandboxErrorCodes.FREE_SANDBOX_OPTIONS, cap.code());
        assertEquals(SandboxErrorCodes.FREE_SANDBOX_OPTIONS,
                fails(() -> sbx.setLifecycle(free.id, new LifecycleInput().removeMaxSpend())).code());
        assertTrue(fake.last().body().get("max_spend").isNull()); // a removal is sent, and refused by redu
        // its lifetime changes as any sandbox's, within its 30 days
        LifecycleChanged lc = sbx.setLifecycle(free.id, new LifecycleInput().timeoutS(7200));
        assertTrue(lc.changed().expiresAt().extended());
        ReduException resize = fails(() -> sbx.resize(free.id, new ResizeInput().vcpus(2)));
        assertEquals(403, resize.status());
        assertEquals(SandboxErrorCodes.FREE_SANDBOX_SIZE, resize.code());
        assertEquals(1, fake.requestsTo("POST", "/resize$").size()); // never sent again by the client
    }

    @Test
    void anAccountTheFreeTierRefusesGetsItsReason() {
        fake.edit(f -> {
            f.viaMcp = true;
            f.freeRefusals.put("proj-a", FakeRedu.TRIAL_EXHAUSTED);
        });
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").free(true)));
        assertEquals(402, e.status());
        assertEquals("trial_exhausted", e.code());
        SandboxLimits.FreeSandbox free = sbx.limits().freeSandbox();
        assertFalse(free.available());
        assertEquals("trial_exhausted", free.reason().code());
        assertNotNull(free.reason().message());
        assertNotNull(free.reason().hint());
    }

    @Test
    void anAccountWhoseSetupIsNotCompleteCannotHaveAFreeSandboxNow() {
        // free_sandbox_unavailable: the gate's first refusal, before the options and the redu MCP's signature
        fake.edit(f -> f.freeRefusals.put("proj-a", FakeRedu.FREE_UNAVAILABLE));
        ReduException e = fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").free(true)));
        assertEquals(403, e.status());
        assertTrue(e.is(SandboxErrorCodes.FREE_SANDBOX_UNAVAILABLE));
        assertEquals("Complete the account's setup, then try again.", e.hint());
        assertEquals(1, fake.requestsTo("POST", "^/v1/sandboxes$").size()); // never sent again by the client
        assertTrue(sbx.list().isEmpty());
        SandboxLimits.FreeSandbox free = sbx.limits().freeSandbox();
        assertFalse(free.available());
        assertEquals(SandboxErrorCodes.FREE_SANDBOX_UNAVAILABLE, free.reason().code());
    }

    // ---- the limits

    @Test
    void limitsSayTheLongestLifeNoEndAndTheFreeSandbox() {
        SandboxLimits l = sbx.limits();
        assertEquals(2592000, l.maxLifetimeS());
        assertEquals(Boolean.FALSE, l.noEnd());
        SandboxLimits.FreeSandbox free = l.freeSandbox();
        assertTrue(free.available());
        assertNull(free.reason());
        assertEquals(1, free.size().vcpus());
        assertEquals(1024, free.size().memoryMb());
        assertEquals(50, free.hoursPerMonth());
        assertEquals(0.0, free.hoursUsed());
        assertEquals(50.0, free.hoursLeft());
        assertNull(free.sandboxId());
        assertTrue(Instant.parse(free.resetsAt()).isAfter(Instant.now()));
        assertTrue(free.month().matches("^\\d{4}-\\d{2}$"), free.month());
        assertTrue(free.counted().contains("suspended time does not"), free.counted());
        assertTrue(free.atLimit().contains("deleted"), free.atLimit());
        assertEquals(2592000, free.maxLifetimeS());
        fake.edit(f -> {
            f.maxLifetimeDays = 0;
            f.freeSeconds.put("proj-a", 12.5 * 3600);
        });
        l = sbx.limits();
        assertEquals(31536000, l.maxLifetimeS());
        assertEquals(Boolean.TRUE, l.noEnd());
        assertEquals(12.5, l.freeSandbox().hoursUsed());
        assertEquals(37.5, l.freeSandbox().hoursLeft());
        assertEquals(2592000, l.freeSandbox().maxLifetimeS()); // never no end, whatever noEnd says of the others
        // an account with no card: 30 days, never no end
        fake.edit(f -> f.noCard.add("proj-a"));
        l = sbx.limits();
        assertEquals(2592000, l.maxLifetimeS());
        assertEquals(Boolean.FALSE, l.noEnd());
    }

    @Test
    void anApiFromBeforeLeavesTheNewFieldsOutAndNothingBreaks() {
        fake.edit(f -> f.lifetimes = false);
        SandboxLimits l = sbx.limits();
        assertNull(l.maxLifetimeS());
        assertNull(l.noEnd());
        assertNull(l.freeSandbox());
        assertEquals(10, l.limits().sandboxes());
        // it refuses what it does not know, as redu's own validation error
        assertEquals("validation_error", fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node").free(true))).code());
        assertEquals("timeout_s", issueField(fails(() -> sbx.create(CreateSandboxInput.of("ubuntu-node")
                .timeoutS(Sandboxes.NO_END)))));
        Sandbox sb = sbx.create(CreateSandboxInput.of("ubuntu-node"));
        assertFalse(sb.free());
        assertNotNull(sb.expiresAt());
    }

    @Test
    void aLostSandboxWithNoEndReadsLostAmongTheEnded() {
        fake.addEnded("proj-a", obj("end_reason", "lost"), 60_000L);
        EndedSandbox e = sbx.listEnded().sandboxes().get(0);
        assertEquals(EndedSandbox.LOST, e.endReason());
        assertEquals("lost", EndedSandbox.LOST);
    }
}
