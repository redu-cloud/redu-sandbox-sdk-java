package cloud.redu.sandbox;

import static cloud.redu.sandbox.Support.client;
import static cloud.redu.sandbox.Support.envelope;
import static cloud.redu.sandbox.Support.fails;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cloud.redu.sandbox.FakeRedu.CommandStep;
import cloud.redu.sandbox.FakeRedu.ExecStep;
import cloud.redu.sandbox.FakeRedu.Injection;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Extend, pause, suspend and resume, files, and background commands. */
class FeaturesTest {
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

    // ---- extend

    @Test
    void extend() throws Exception {
        ExtendedSandbox x = sbx.extend(id, 7200);
        assertTrue(x.extended());
        assertFalse(x.capped());
        assertEquals(id, x.id());
        assertNotNull(x.previousExpiresAt());
        assertTrue(Instant.parse(x.expiresAt()).isAfter(Instant.parse(x.previousExpiresAt())));
        assertNotNull(x.maxExpiresAt());
        assertEquals(FakeRedu.M.readTree("{\"timeout_s\":7200}"), fake.last().body());
        assertEquals("", fake.last().header("Idempotency-Key"));
    }

    @Test
    void extendShorterKeepsTheEndAndPast30DaysIsCapped() {
        ExtendedSandbox shorter = sbx.extend(id, 60);
        assertFalse(shorter.extended());
        assertEquals(shorter.previousExpiresAt(), shorter.expiresAt());
        ExtendedSandbox longer = sbx.extend(id, 2592000 - 3600);
        assertTrue(longer.extended());
        assertFalse(longer.capped());
        String old = fake.addSandbox("proj-a", s -> s.createdAt = Instant.now().minusSeconds(86400)).id;
        ExtendedSandbox capped = sbx.extend(old, 2592000);
        assertTrue(capped.extended());
        assertTrue(capped.capped());
        assertEquals(capped.maxExpiresAt(), capped.expiresAt());
    }

    @Test
    void extendSendsAGivenKey() {
        sbx.extend(id, 600, new ExtendOptions().idempotencyKey("keep-1"));
        assertEquals("keep-1", fake.last().header("Idempotency-Key"));
    }

    @Test
    void extendPending() {
        fake.edit(f -> f.pendingExtend = 2);
        ExtendedSandbox x = sbx.extend(id, 7200);
        assertTrue(x.extended());
        assertEquals(3, fake.requestsTo("GET", "/requests/sandbox-extend-").size());
        fake.edit(f -> f.pendingExtend = 1);
        Started<ExtendedSandbox> s = sbx.startExtend(id, 9000, null);
        assertEquals(RequestKind.EXTEND, RequestKind.of(s.pending().workflowId()));
        assertNotNull(sbx.waitForRequest(s.pending().workflowId(), null).extended());
    }

    @Test
    void extendRefusals() {
        fake.edit(f -> f.rows.get(id).deleting = true);
        ReduException e = fails(() -> sbx.extend(id, 600));
        assertEquals(409, e.status());
        assertEquals("sandbox_deleting", e.code());
        String other = fake.addSandbox("proj-a", null).id;
        fake.inject(Injection.on("POST", "/extend$").respond(envelope(402, "max_spend_reached", "Spend cap reached.")));
        assertEquals("max_spend_reached", fails(() -> sbx.extend(other, 600)).code());
        assertEquals("validation_error", fails(() -> sbx.extend(other, 10)).code());
    }

    @Test
    void extendLostAnswerIsNotSentAgain() {
        sbx.list();
        fake.inject(Injection.on("POST", "/extend$").dropAfter());
        assertEquals(ReduException.NETWORK_ERROR, fails(() -> sbx.extend(id, 600)).code());
        assertEquals(1, fake.requestsTo("POST", "/extend$").size());
    }

    // ---- pause, suspend, resume

    @Test
    void pause() {
        SandboxState s = sbx.pause(id);
        assertEquals("pause", s.action());
        assertEquals("paused", s.status());
        assertFalse(s.already());
        assertNull(s.from());
        assertNotNull(s.expiresAt());
        assertEquals(0, fake.last().raw().length);
        assertEquals("", fake.last().header("Idempotency-Key"));
        assertTrue(sbx.pause(id).already());
        ReduException e = fails(() -> sbx.exec(id, ExecInput.command("true")));
        assertEquals("sandbox_not_running", e.code());
        assertEquals(Ran.NO, e.ran());
        assertEquals("running", sbx.resume(id).status());
    }

    @Test
    void suspendResumeFromDisk() {
        assertEquals("suspended", sbx.suspend(id).status());
        assertEquals("suspended", sbx.get(id).status());
        SandboxState r = sbx.resume(id);
        assertEquals("running", r.status());
        assertEquals("disk", r.from());
        assertTrue(sbx.resume(id).already());
    }

    @Test
    void aCommandResumesASuspendedSandbox() {
        sbx.suspend(id);
        ExecOutcome out = sbx.exec(id, ExecInput.command("true"));
        assertTrue(out.resumed());
        assertEquals("running", sbx.get(id).status());
    }

    @Test
    void cannotSuspendAndResumeUnavailable() {
        fake.edit(f -> f.cannotSuspend = true);
        assertEquals("sandbox_cannot_suspend", fails(() -> sbx.suspend(id)).code());
        sbx.suspend(id);
        fake.edit(f -> f.resumeUnavailable = true);
        ReduException e = fails(() -> sbx.resume(id));
        assertEquals("sandbox_resume_unavailable", e.code());
        assertEquals("suspended", sbx.get(id).status());
        assertEquals("sandbox_suspended", fails(() -> sbx.pause(id)).code());
    }

    @Test
    void statePendingAndBusy() {
        fake.edit(f -> f.pendingState = 2);
        assertEquals("paused", sbx.pause(id).status());
        fake.edit(f -> f.pendingState = 5);
        Started<SandboxState> s = sbx.startSuspend(id);
        assertEquals("sandbox-state-" + id, s.pending().workflowId());
        ReduException e = fails(() -> sbx.startResume(id));
        assertEquals("sandbox_state_busy", e.code());
        assertEquals("suspended", sbx.waitForRequest(s.pending().workflowId(), null).state().status());
        Started<SandboxState> resumed = sbx.startResume(id);
        assertTrue(resumed.isDone());
        assertEquals("disk", resumed.value().from());
    }

    @Test
    void stateFailureAfter202() {
        sbx.suspend(id);
        fake.edit(f -> f.pendingState = 1);
        ReduException e = fails(() -> sbx.pause(id));
        assertEquals("sandbox_suspended", e.code());
        assertEquals("sandbox-state-" + id, e.workflowId());
    }

    // ---- files

    @Test
    void readFile() {
        fake.putFile(id, "/root/a b+c.txt", "hello".getBytes(StandardCharsets.UTF_8));
        assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8), sbx.readFile(id, "/root/a b+c.txt"));
        assertEquals("/root/a b+c.txt", fake.last().query().get("path"));
        assertEquals("application/octet-stream, application/json", fake.last().header("Accept"));
        fake.putFile(id, "/bin.dat", new byte[] {0, (byte) 0xff, 10, 13});
        assertArrayEquals(new byte[] {0, (byte) 0xff, 10, 13}, sbx.readFile(id, "/bin.dat"));
    }

    @Test
    void readFileRefusals() {
        assertEquals("file_not_found", fails(() -> sbx.readFile(id, "/nope")).code());
        fake.edit(f -> f.fileReadMax = 4);
        fake.putFile(id, "/big", new byte[10]);
        ReduException e = fails(() -> sbx.readFile(id, "/big"));
        assertEquals(413, e.status());
        assertEquals("file_too_large", e.code());
        assertTrue(e.reduMessage().contains("10 bytes"), e.reduMessage());
        int before = fake.seenCount();
        assertThrows(IllegalArgumentException.class, () -> sbx.readFile(id, "relative.txt"));
        assertThrows(IllegalArgumentException.class, () -> sbx.readFile(id, "/" + "a".repeat(4096)));
        assertThrows(IllegalArgumentException.class, () -> sbx.readFile(id, "/a\0b"));
        assertEquals(before, fake.seenCount());
    }

    @Test
    void readFileRange() {
        fake.putFile(id, "/f", "0123456789".getBytes(StandardCharsets.UTF_8));
        FileRange r = sbx.readFileRange(id, "/f", 2, 3);
        assertEquals("234", new String(r.data(), StandardCharsets.UTF_8));
        assertEquals(2, r.offset());
        assertEquals(5, r.next());
        assertEquals(10, r.size());
        assertEquals("bytes=2-4", fake.last().header("Range"));
        FileRange rest = sbx.readFileRange(id, "/f", 7, 0);
        assertEquals("789", new String(rest.data(), StandardCharsets.UTF_8));
        assertEquals("bytes=7-", fake.last().header("Range"));
        ReduException e = fails(() -> sbx.readFileRange(id, "/f", 10, 0));
        assertEquals(416, e.status());
        assertEquals("range_not_satisfiable", e.code());
        assertThrows(IllegalArgumentException.class, () -> sbx.readFileRange(id, "/f", -1, 0));
        assertFalse(r.toString().contains("234"));
    }

    @Test
    void readLargeFile() throws Exception {
        fake.edit(f -> f.fileReadMax = 10);
        byte[] data = "abcdefghijklmnopqrstuvwxyz012345678".getBytes(StandardCharsets.UTF_8);
        fake.putFile(id, "/large", data);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(data.length, sbx.readLargeFile(id, "/large", out));
        assertArrayEquals(data, out.toByteArray());
        assertEquals(4, fake.requestsTo("GET", "/files$").size());
        List<Long> offsets = new ArrayList<>();
        sbx.readFileRanges(id, "/large", new FileReadOptions().offset(5).chunkBytes(7), p -> offsets.add(p.offset()));
        assertEquals(List.of(5L, 12L, 19L, 26L, 33L), offsets);
        sbx.readFileRanges(id, "/large", new FileReadOptions().offset(35), p -> offsets.add(-1L));
        assertEquals(5, offsets.size());
    }

    @Test
    void readFileRangesWithAnUnknownSize() {
        fake.edit(f -> {
            f.fileReadMax = 4;
            f.unknownSize = true;
        });
        fake.putFile(id, "/proc/x", "0123456789".getBytes(StandardCharsets.UTF_8));
        StringBuilder got = new StringBuilder();
        sbx.readFileRanges(id, "/proc/x", p -> {
            assertEquals(-1, p.size());
            got.append(new String(p.data(), StandardCharsets.UTF_8));
        });
        assertEquals("0123456789", got.toString());
    }

    @Test
    void writeFile() {
        byte[] data = "print('hi')\n".getBytes(StandardCharsets.UTF_8);
        WrittenFile w = sbx.writeFile(id, "/root/app/main.py", data, new WriteFileOptions().mode("0755"));
        assertEquals("/root/app/main.py", w.path());
        assertEquals(data.length, w.bytes());
        assertEquals("application/octet-stream", fake.last().header("Content-Type"));
        assertEquals("0755", fake.last().query().get("mode"));
        assertArrayEquals(data, fake.fileOf(id, "/root/app/main.py"));
        assertEquals(0, sbx.writeFile(id, "/empty", null).bytes());
        int before = fake.seenCount();
        assertThrows(IllegalArgumentException.class,
                () -> sbx.writeFile(id, "/x", new byte[Sandboxes.FILE_WRITE_MAX_BYTES + 1]));
        assertThrows(IllegalArgumentException.class,
                () -> sbx.writeFile(id, "/x", data, new WriteFileOptions().mode("rwx")));
        assertEquals(before, fake.seenCount());
        assertEquals(12517376, Sandboxes.FILE_WRITE_MAX_BYTES);
    }

    @Test
    void fileOnAPausedSandbox() {
        sbx.pause(id);
        assertEquals("sandbox_not_running", fails(() -> sbx.writeFile(id, "/x", new byte[1])).code());
    }

    // ---- background commands

    void script(CommandStep... steps) {
        fake.edit(f -> f.commandScripts.add(List.of(steps)));
    }

    @Test
    void startCommand() throws Exception {
        StartedCommand c = sbx.startCommand(id, CommandInput.command("npm run build").cwd("/root/app"));
        assertEquals(Command.RUNNING, c.command().status());
        assertEquals("npm run build", c.command().cmdline());
        assertEquals(1, c.attempts());
        assertTrue(c.idempotencyKey().startsWith("sdk-"));
        assertEquals(c.idempotencyKey(), fake.last().header("Idempotency-Key"));
        assertEquals(FakeRedu.M.readTree("{\"command\":\"npm run build\",\"cwd\":\"/root/app\"}"),
                fake.last().body());
        StartedCommand a = sbx.startCommand(id, CommandInput.argv("sleep", "1").timeoutMs(60000),
                new ExecOptions().idempotencyKey("bg-1"));
        assertEquals("sleep 1", a.command().cmdline());
        assertEquals("bg-1", a.idempotencyKey());
    }

    @Test
    void startCommandLostAnswerSameKey() {
        fake.inject(Injection.on("POST", "/commands$").dropAfter());
        StartedCommand c = sbx.startCommand(id, CommandInput.command("make"));
        assertEquals(2, c.attempts());
        for (FakeRedu.Seen s : fake.requestsTo("POST", "/commands$")) {
            assertEquals(c.idempotencyKey(), s.header("Idempotency-Key"));
        }
        assertEquals(1, fake.commandsStarted);
    }

    @Test
    void startCommandBusyAndNotStarted() {
        fake.edit(f -> {
            f.startPlans.add(List.of(ExecStep.fail(FakeRedu.NOT_STARTED)));
            f.startPlans.add(List.of(ExecStep.ok()));
        });
        StartedCommand c = sbx.startCommand(id, CommandInput.command("make"));
        assertEquals(2, c.attempts());
        List<FakeRedu.Seen> r = fake.requestsTo("POST", "/commands$");
        assertNotEquals(r.get(0).header("Idempotency-Key"), r.get(1).header("Idempotency-Key"));

        fake.edit(f -> f.startPlans.add(List.of(ExecStep.fail(FakeRedu.NOT_STARTED))));
        ReduException e = fails(() -> sbx.startCommand(id, CommandInput.command("make2"),
                new ExecOptions().idempotencyKey("mine")));
        assertEquals(Ran.NO, e.ran());
        assertEquals("mine", e.idempotencyKey());

        for (int i = 0; i < 15; i++) {
            script(new CommandStep("", null, null, null));
            sbx.startCommand(id, CommandInput.command("sleep " + i));
        }
        ReduException busy = fails(() -> sbx.startCommand(id, CommandInput.command("one more")));
        assertEquals(429, busy.status());
        assertEquals("sandbox_busy", busy.code());
        assertEquals(Ran.NO, busy.ran());
    }

    @Test
    void getCommand() {
        script(new CommandStep("one\n", "warn\n", null, null), new CommandStep("two\n", null, 3, null));
        StartedCommand c = sbx.startCommand(id, CommandInput.command("job"));
        CommandOutput o = sbx.getCommand(id, c.id());
        assertEquals("one\n", o.stdout());
        assertEquals("warn\n", o.stderr());
        assertEquals(4, o.stdoutNext());
        assertTrue(o.command().isRunning());
        assertEquals(4242, o.command().pid());
        CommandOutput p = sbx.getCommand(id, c.id(), new GetCommandOptions().stdoutOffset(o.stdoutNext())
                .stderrOffset(o.stderrNext()).waitMs(1000));
        assertEquals("two\n", p.stdout());
        assertEquals("", p.stderr());
        assertEquals(Command.EXITED, p.command().status());
        assertEquals(3, p.command().exitCode());
        assertEquals(1234.5, p.command().durationMs());
        assertEquals("4", fake.last().query().get("stdout_offset"));
        assertEquals("1000", fake.last().query().get("wait_ms"));
        assertThrows(IllegalArgumentException.class,
                () -> sbx.getCommand(id, c.id(), new GetCommandOptions().waitMs(-1)));
    }

    @Test
    void listCommandsAndNotFound() {
        StartedCommand c = sbx.startCommand(id, CommandInput.command("a"));
        List<Command> l = sbx.listCommands(id);
        assertEquals(1, l.size());
        assertEquals(c.id(), l.get(0).id());
        ReduException e = fails(() -> sbx.getCommand(id, "11111111-2222-4333-8444-555555555555"));
        assertEquals("command_not_found", e.code());
        assertEquals(1, fake.requestsTo("GET", "/commands/").size());
    }

    @Test
    void stopCommand() {
        script(new CommandStep("", null, null, null));
        StartedCommand c = sbx.startCommand(id, CommandInput.command("server"));
        Command stopped = sbx.stopCommand(id, c.id(), Sandboxes.SIGNAL_KILL);
        assertEquals(Command.EXITED, stopped.status());
        assertEquals(9, stopped.signal());
        assertEquals("KILL", fake.last().query().get("signal"));
        script(new CommandStep("", null, null, null));
        StartedCommand d = sbx.startCommand(id, CommandInput.command("x"));
        assertEquals(15, sbx.stopCommand(id, d.id()).signal());
        assertEquals("TERM", fake.last().query().get("signal"));
        assertEquals(9, sbx.stopCommand(id, c.id(), "TERM").signal()); // an ended command is answered as it is
        assertThrows(IllegalArgumentException.class, () -> sbx.stopCommand(id, c.id(), "BOOM"));
    }

    @Test
    void followCommand() {
        script(new CommandStep("a", null, null, null), new CommandStep("", null, null, null),
                new CommandStep("b", "e", 0, null));
        StartedCommand c = sbx.startCommand(id, CommandInput.command("job"));
        List<CommandOutput> got = new ArrayList<>();
        Command end = sbx.followCommand(id, c.id(), got::add);
        assertEquals(Command.EXITED, end.status());
        assertEquals(2, got.size()); // the read with no output is not handed on
        assertEquals("a", got.get(0).stdout());
        assertEquals("b", got.get(1).stdout());
        assertEquals("20000", fake.requestsTo("GET", "/commands/").get(0).query().get("wait_ms"));
        RuntimeException stop = new IllegalStateException("enough");
        script(new CommandStep("x", null, null, null), new CommandStep("y", null, 0, null));
        StartedCommand d = sbx.startCommand(id, CommandInput.command("job2"));
        assertEquals(stop, assertThrows(IllegalStateException.class, () -> sbx.followCommand(id, d.id(), o -> {
            throw stop;
        })));
        // A wait longer than the API takes (20000 ms) is sent as 20000.
        script(new CommandStep("z", null, 0, null));
        StartedCommand e = sbx.startCommand(id, CommandInput.command("job3"));
        sbx.followCommand(id, e.id(), new FollowOptions().waitMs(30000), o -> {
        });
        assertEquals("20000", fake.last().query().get("wait_ms"));
    }

    @Test
    void waitForCommandReadsOnWhileMore() {
        fake.edit(f -> f.maxOutputBytes = 3);
        script(new CommandStep("abcdefgh", "12345", 0, null));
        StartedCommand c = sbx.startCommand(id, CommandInput.command("job"));
        CommandEnd end = sbx.waitForCommand(id, c.id());
        assertEquals("abcdefgh", end.stdout());
        assertEquals("12345", end.stderr());
        assertEquals(0, end.command().exitCode());
        assertEquals(0, end.stdoutLost());
    }

    @Test
    void waitForCommandCountsLostOutput() {
        fake.edit(f -> f.keepBytes = 4);
        script(new CommandStep("abcdefgh", null, 0, null));
        StartedCommand c = sbx.startCommand(id, CommandInput.command("job"));
        CommandEnd end = sbx.waitForCommand(id, c.id());
        assertEquals("efgh", end.stdout());
        assertEquals(4, end.stdoutLost());
    }

    @Test
    void aLostCommand() {
        script(new CommandStep("half", null, null, "the sandbox stopped answering"));
        StartedCommand c = sbx.startCommand(id, CommandInput.command("job"));
        CommandEnd end = sbx.waitForCommand(id, c.id());
        assertEquals(Command.LOST, end.command().status());
        assertEquals("the sandbox stopped answering", end.command().error());
        assertNull(end.command().exitCode());
    }

    @Test
    void followCommandTimeoutBoundsEachReadToTheTimeLeft() {
        script(new CommandStep("x", null, null, null));
        StartedCommand c = sbx.startCommand(id, CommandInput.command("server"));
        ReduException e = fails(() -> sbx.followCommand(id, c.id(),
                new FollowOptions().timeout(Duration.ofMillis(150)), o -> { }));
        assertEquals(ReduException.WAIT_TIMEOUT, e.code());
        assertEquals(1, e.details().get("stdout_offset").asLong());
        assertEquals(0, e.details().get("stderr_offset").asLong());
        assertTrue(e.hint().contains("stdoutOffset 1"), e.hint());
        for (FakeRedu.Seen s : fake.requestsTo("GET", "/commands/")) {
            String w = s.query().getOrDefault("wait_ms", "0");
            assertTrue(Integer.parseInt(w) <= 150, w);
        }
        ReduException again = fails(() -> sbx.waitForCommand(id, c.id(), new FollowOptions().stdoutOffset(1)
                .timeout(Duration.ofMillis(50)).waitMs(10)));
        assertEquals(ReduException.WAIT_TIMEOUT, again.code());
        assertThrows(IllegalArgumentException.class,
                () -> sbx.followCommand(id, c.id(), new FollowOptions().timeout(Duration.ofSeconds(-1)), o -> { }));
    }

    @Test
    void aReadOfACommandThatDropsOrIsBusyIsReadAgain() {
        script(new CommandStep("a", null, null, null), new CommandStep("b", null, 0, null));
        StartedCommand c = sbx.startCommand(id, CommandInput.command("job"));
        fake.inject(Injection.on("GET", "/commands/").drop());
        fake.inject(Injection.on("GET", "/commands/").respond(envelope(429, "sandbox_busy", "Too many waits.")));
        CommandEnd end = sbx.waitForCommand(id, c.id());
        assertEquals("ab", end.stdout());
        assertEquals(0, end.command().exitCode());
    }
}
