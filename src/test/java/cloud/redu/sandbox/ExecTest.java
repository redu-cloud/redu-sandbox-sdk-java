package cloud.redu.sandbox;

import static cloud.redu.sandbox.Support.client;
import static cloud.redu.sandbox.Support.envelope;
import static cloud.redu.sandbox.Support.fails;
import static cloud.redu.sandbox.Support.proxyPage;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cloud.redu.sandbox.FakeRedu.ExecStep;
import cloud.redu.sandbox.FakeRedu.Injection;
import cloud.redu.sandbox.FakeRedu.Resp;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Exec's Idempotency-Key and its answers: the same rules as redu-sandbox-sdk-go exec.go, one test per row of its table.
 */
class ExecTest {
    static final String EXEC = "/exec$";

    FakeRedu fake;
    Sandboxes sbx;
    String id;

    @BeforeEach
    void start() throws Exception {
        fake = new FakeRedu();
        sbx = client(fake).sandboxes();
        id = fake.addSandbox("proj-a", null).id;
    }

    @AfterEach
    void stop() {
        fake.close();
    }

    void plan(ExecStep... steps) {
        fake.edit(f -> f.execPlans.add(List.of(steps)));
    }

    List<FakeRedu.Seen> execs() {
        return fake.requestsTo("POST", EXEC);
    }

    void allUnderOneKey(String key) {
        for (FakeRedu.Seen s : execs()) {
            assertEquals(key, s.header("Idempotency-Key"));
        }
    }

    @Test
    void resultAndAKeyOnEveryCall() {
        ExecOutcome out = sbx.exec(id, ExecInput.command("echo hi"));
        assertEquals(0, out.exitCode());
        assertEquals("ran: echo hi\n", out.stdout());
        assertEquals("", out.stderr());
        assertEquals(12.5, out.durationMs()); // a fraction, as production sends it
        assertEquals(1, out.attempts());
        assertTrue(out.idempotencyKey().startsWith("sdk-"), out.idempotencyKey());
        assertEquals(out.idempotencyKey(), fake.last().header("Idempotency-Key"));
        ExecOutcome again = sbx.exec(id, ExecInput.command("echo hi"));
        assertNotEquals(out.idempotencyKey(), again.idempotencyKey());
    }

    @Test
    void argvAndOptionsAreSentAsGivenWithTheCallersKey() throws Exception {
        ExecOutcome out = sbx.exec(id, ExecInput.argv("node", "-e", "console.log(1)").env(Map.of("A", "1"))
                .cwd("/root").stdin("in").timeoutMs(5000), new ExecOptions().idempotencyKey("my-key"));
        assertEquals("my-key", out.idempotencyKey());
        assertEquals("my-key", fake.last().header("Idempotency-Key"));
        assertEquals(FakeRedu.M.readTree("{\"argv\":[\"node\",\"-e\",\"console.log(1)\"],\"env\":{\"A\":\"1\"},"
                + "\"cwd\":\"/root\",\"stdin\":\"in\",\"timeout_ms\":5000}"), fake.last().body());
    }

    @Test
    void anExecWithoutACommandIsRefusedBeforeSending() {
        assertThrows(IllegalArgumentException.class, () -> sbx.exec(id, null));
        assertThrows(IllegalArgumentException.class, () -> ExecInput.command(""));
        assertThrows(IllegalArgumentException.class, () -> ExecInput.argv());
        assertEquals(0, execs().size());
    }

    @Test
    void pendingIsSentAgainWithTheSameKeyAndRunsOnce() {
        plan(ExecStep.waiting(), ExecStep.ok());
        ExecOutcome out = sbx.exec(id, ExecInput.command("make"));
        assertEquals(2, out.attempts());
        assertEquals(2, execs().size());
        allUnderOneKey(out.idempotencyKey());
        assertEquals(1, fake.runsStarted);
    }

    @Test
    void lostConnectionAfterStartIsSentAgainWithTheSameKey() {
        fake.inject(Injection.on("POST", EXEC).dropAfter());
        ExecOutcome out = sbx.exec(id, ExecInput.command("make"));
        assertEquals(2, out.attempts());
        allUnderOneKey(out.idempotencyKey());
        assertEquals(1, fake.runsStarted);
    }

    @Test
    void proxyPageIsSentAgainWithTheSameKey() {
        fake.inject(Injection.on("POST", EXEC).replaceAfter(proxyPage(504)));
        ExecOutcome out = sbx.exec(id, ExecInput.command("make"));
        assertEquals(2, out.attempts());
        allUnderOneKey(out.idempotencyKey());
        assertEquals(1, fake.runsStarted);
    }

    @Test
    void nonJson2xxGotThroughAndIsSentAgainWithTheSameKey() {
        fake.inject(Injection.on("POST", EXEC).replaceAfter(Resp.text(200, "text/html", "<html>hi</html>")));
        ExecOutcome out = sbx.exec(id, ExecInput.command("make"));
        assertEquals(2, out.attempts());
        allUnderOneKey(out.idempotencyKey());
    }

    @Test
    void nonJson2xxOnTheLastAttemptIsRanUnknown() {
        fake.inject(Injection.on("POST", EXEC).replaceAfter(Resp.text(200, "text/html", "<html>hi</html>")));
        ReduException e = fails(() -> sbx.exec(id, ExecInput.command("make"), new ExecOptions().maxAttempts(1)));
        assertEquals(ReduException.UNEXPECTED_ANSWER, e.code());
        assertEquals(Ran.UNKNOWN, e.ran());
        assertTrue(e.idempotencyKey().startsWith("sdk-"));
    }

    @Test
    void outcomeUnknownOnceIsAskedAgain() {
        plan(ExecStep.fail(FakeRedu.OUTCOME_UNKNOWN), ExecStep.ok());
        ExecOutcome out = sbx.exec(id, ExecInput.command("make"));
        assertEquals(2, out.attempts());
        allUnderOneKey(out.idempotencyKey());
    }

    @Test
    void outcomeUnknownTwiceIsRanUnknown() {
        plan(ExecStep.fail(FakeRedu.OUTCOME_UNKNOWN));
        ReduException e = fails(() -> sbx.exec(id, ExecInput.command("make")));
        assertEquals(502, e.status());
        assertEquals("exec_outcome_unknown", e.code());
        assertEquals(Ran.UNKNOWN, e.ran());
        assertEquals(2, execs().size());
        allUnderOneKey(e.idempotencyKey());
    }

    @Test
    void resultLostRanAndIsNeverRepeated() {
        plan(ExecStep.fail(FakeRedu.RESULT_LOST));
        ReduException e = fails(() -> sbx.exec(id, ExecInput.command("make")));
        assertEquals("exec_result_lost", e.code());
        assertEquals(Ran.YES, e.ran());
        assertEquals(1, execs().size());
    }

    @Test
    void notStartedUnderOwnKeyIsTriedOnceUnderANewKey() {
        plan(ExecStep.fail(FakeRedu.NOT_STARTED));
        plan(ExecStep.ok());
        ExecOutcome out = sbx.exec(id, ExecInput.command("make"));
        assertEquals(2, out.attempts());
        List<FakeRedu.Seen> r = execs();
        assertNotEquals(r.get(0).header("Idempotency-Key"), r.get(1).header("Idempotency-Key"));
        assertEquals(r.get(1).header("Idempotency-Key"), out.idempotencyKey());
    }

    @Test
    void notStartedTwiceUnderOwnKeysIsRanNo() {
        plan(ExecStep.fail(FakeRedu.NOT_STARTED));
        plan(ExecStep.fail(FakeRedu.NOT_STARTED));
        ReduException e = fails(() -> sbx.exec(id, ExecInput.command("make")));
        assertEquals(Ran.NO, e.ran());
        assertEquals(2, execs().size());
    }

    @Test
    void notStartedUnderCallersKeyIsReturnedRanNo() {
        plan(ExecStep.fail(FakeRedu.NOT_STARTED));
        ReduException e = fails(() -> sbx.exec(id, ExecInput.command("make"),
                new ExecOptions().idempotencyKey("mine")));
        assertEquals(503, e.status());
        assertEquals("exec_not_started", e.code());
        assertEquals(Ran.NO, e.ran());
        assertEquals("mine", e.idempotencyKey());
        assertEquals(FakeRedu.KEYED_RAN_NOTHING_HINT, e.hint());
        assertEquals(1, execs().size());
    }

    @Test
    void sandboxBusyIsNotARateLimit() {
        plan(ExecStep.fail(FakeRedu.BUSY));
        plan(ExecStep.ok());
        assertEquals(2, sbx.exec(id, ExecInput.command("make")).attempts());
        plan(ExecStep.fail(FakeRedu.BUSY));
        ReduException e = fails(() -> sbx.exec(id, ExecInput.command("make2"),
                new ExecOptions().idempotencyKey("mine")));
        assertEquals(429, e.status());
        assertEquals("sandbox_busy", e.code());
        assertEquals(Ran.NO, e.ran());
        assertEquals(3, execs().size());
    }

    @Test
    void keyReusedForAnotherCommand() {
        sbx.exec(id, ExecInput.command("echo a"), new ExecOptions().idempotencyKey("k1"));
        ReduException e = fails(() -> sbx.exec(id, ExecInput.command("echo b"),
                new ExecOptions().idempotencyKey("k1")));
        assertEquals(409, e.status());
        assertEquals("idempotency_key_reused", e.code());
        assertEquals(Ran.NO, e.ran());
    }

    @Test
    void sameKeySameCommandIsAnsweredFromTheFirstRun() {
        ExecOutcome a = sbx.exec(id, ExecInput.command("date"), new ExecOptions().idempotencyKey("k2"));
        ExecOutcome b = sbx.exec(id, ExecInput.command("date"), new ExecOptions().idempotencyKey("k2"));
        assertEquals(a.stdout(), b.stdout());
        assertEquals(1, fake.runsStarted);
    }

    @Test
    void notFoundAfterLostAnswerIsRanUnknown() {
        fake.inject(Injection.on("POST", EXEC).dropAfter());
        fake.inject(Injection.on("POST", EXEC).respond(envelope(404, "sandbox_not_found", "No such sandbox.")));
        ReduException e = fails(() -> sbx.exec(id, ExecInput.command("make")));
        assertEquals("sandbox_not_found", e.code());
        assertEquals(Ran.UNKNOWN, e.ran());
    }

    @Test
    void notFoundAfterA202IsRanUnknown() {
        // A 202 means the command may start later: a refusal from before any run says nothing about that one.
        fake.inject(Injection.on("POST", EXEC).respond(Resp.json(202,
                FakeRedu.obj("status", "pending", "workflow_id", "sandbox-exec-key-x", "message", "No result yet."))));
        fake.inject(Injection.on("POST", EXEC).respond(envelope(404, "sandbox_not_found", "No such sandbox.")));
        ReduException e = fails(() -> sbx.exec(id, ExecInput.command("make")));
        assertEquals("sandbox_not_found", e.code());
        assertEquals(Ran.UNKNOWN, e.ran());
        assertEquals(2, execs().size());
        allUnderOneKey(e.idempotencyKey());
    }

    @Test
    void runsOwnNothingRanOutcomeAfterLostAnswerIsRanNo() {
        fake.inject(Injection.on("POST", EXEC).drop());
        fake.inject(Injection.on("POST", EXEC).respond(envelope(409, "sandbox_not_running", "Not running.")));
        ReduException e = fails(() -> sbx.exec(id, ExecInput.command("make")));
        assertEquals("sandbox_not_running", e.code());
        assertEquals(Ran.NO, e.ran());
    }

    @Test
    void notFoundOnTheFirstRequestRanNothing() {
        ReduException e = fails(() -> sbx.exec(UUID.randomUUID().toString(), ExecInput.command("make")));
        assertEquals(404, e.status());
        assertEquals(Ran.NO, e.ran());
        assertNotNull(e.idempotencyKey());
    }

    @Test
    void pendingOnEveryAttemptIsStillPending() {
        plan(ExecStep.waiting());
        ReduException e = fails(() -> sbx.exec(id, ExecInput.command("sleep 100")));
        assertEquals(ReduException.STILL_PENDING, e.code());
        assertEquals(Ran.UNKNOWN, e.ran());
        assertEquals(ExecOptions.DEFAULT_ATTEMPTS, execs().size());
        assertTrue(e.hint().contains(e.idempotencyKey()), e.hint());
        assertTrue(e.workflowId().startsWith("sandbox-exec-key-"), e.workflowId());
        allUnderOneKey(e.idempotencyKey());
    }

    @Test
    void noAnswerWithinTheRequestTimeoutIsRetriedWithTheSameKey() {
        fake.inject(Injection.on("POST", EXEC).delay(1200));
        Sandboxes s = Support.builder(fake).apiKey(FakeRedu.KEY_OK).requestTimeout(Duration.ofMillis(300)).build()
                .sandboxes();
        ExecOutcome out = s.exec(id, ExecInput.command("make"));
        assertEquals(2, out.attempts());
        allUnderOneKey(out.idempotencyKey());
    }

    @Test
    void canceledInFlightIsRanUnknown() throws Exception {
        fake.inject(Injection.on("POST", EXEC).delay(3000));
        ReduException[] got = new ReduException[1];
        Thread th = new Thread(() -> {
            try {
                sbx.exec(id, ExecInput.command("make"));
            } catch (ReduException e) {
                got[0] = e;
            }
        });
        th.start();
        Thread.sleep(300);
        th.interrupt();
        th.join(5000);
        assertNotNull(got[0]);
        assertEquals(ReduException.CANCELED, got[0].code());
        assertEquals(Ran.UNKNOWN, got[0].ran());
    }

    @Test
    void rateLimitIsSentAgainWithTheSameKey() {
        fake.inject(Injection.on("POST", EXEC).respond(envelope(429, "rate_limited", "Slow down.")
                .header("Retry-After", "0")));
        ExecOutcome out = sbx.exec(id, ExecInput.command("make"));
        assertEquals(1, out.attempts()); // the transport's own retry: the limits answer before any route runs
        assertEquals(2, execs().size());
        allUnderOneKey(out.idempotencyKey());
    }

    @Test
    void aSignalEndedCommandHasNoExitCode() {
        plan(ExecStep.ok("exit_code", null, "signal", 9));
        ExecOutcome out = sbx.exec(id, ExecInput.command("kill -9 $$"));
        assertEquals(null, out.exitCode());
        assertEquals(9, out.signal());
    }
}
