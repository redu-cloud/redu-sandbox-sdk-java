package cloud.redu.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The README's code is the code the tests compile and run. */
class ReadmeTest {
    /** The fenced java blocks of a Markdown file, in order. */
    static List<String> readmeBlocks(String file) throws Exception {
        List<String> out = new ArrayList<>();
        List<String> cur = null;
        for (String line : Files.readAllLines(Paths.get(file), StandardCharsets.UTF_8)) {
            if (cur == null && line.trim().equals("```java")) {
                cur = new ArrayList<>();
            } else if (cur != null && line.trim().equals("```")) {
                out.add(String.join("\n", cur));
                cur = null;
            } else if (cur != null) {
                cur.add(line);
            }
        }
        return out;
    }

    /** The blocks between the begin and end comments (readme or short) of ReadmeExamples.java, dedented, in order. */
    static List<String> exampleBlocks(String kind) throws Exception {
        List<String> out = new ArrayList<>();
        List<String> cur = null;
        for (String line : Files.readAllLines(Paths.get("src/test/java/cloud/redu/sandbox/ReadmeExamples.java"),
                StandardCharsets.UTF_8)) {
            if (line.trim().equals("// " + kind + ":begin")) {
                cur = new ArrayList<>();
            } else if (line.trim().equals("// " + kind + ":end")) {
                out.add(dedent(cur));
                cur = null;
            } else if (cur != null) {
                cur.add(line);
            }
        }
        return out;
    }

    static String dedent(List<String> lines) {
        int min = Integer.MAX_VALUE;
        for (String l : lines) {
            if (!l.isBlank()) {
                min = Math.min(min, l.length() - l.stripLeading().length());
            }
        }
        List<String> out = new ArrayList<>();
        for (String l : lines) {
            out.add(l.isBlank() ? "" : l.substring(min));
        }
        return String.join("\n", out);
    }

    @Test
    void readmeJavaBlocksAreTheCompiledExamples() throws Exception {
        List<String> readme = readmeBlocks("docs/reference.md");
        List<String> examples = exampleBlocks("readme");
        assertTrue(readme.size() >= 10, "the reference has " + readme.size() + " java blocks");
        assertEquals(examples.size(), readme.size(), "reference java blocks vs ReadmeExamples blocks");
        for (int i = 0; i < readme.size(); i++) {
            assertEquals(examples.get(i), readme.get(i), "reference java block " + (i + 1));
        }
    }

    /** The README's own blocks (the quick start and the options), and the quick start's run variant. */
    @Test
    void theShortReadmeJavaBlocksAreTheCompiledExamples() throws Exception {
        List<String> readme = readmeBlocks("README.md");
        List<String> examples = exampleBlocks("short");
        assertEquals(2, examples.size(), "the short README's examples");
        assertEquals(examples.size(), readme.size(), "README java blocks (the quick start and the options)");
        List<String> code = readme;
        for (int i = 0; i < examples.size(); i++) {
            assertEquals(examples.get(i), code.get(i), "README java block " + (i + 1));
        }
        // the run variant is the quick start without its first line
        String quick = code.get(0);
        assertEquals(quick.substring(quick.indexOf('\n') + 1), exampleBlocks("short-run").get(0), "the quick start's run variant");
    }

    @Test
    void readmeExamplesRunAgainstTheFake() throws Exception {
        try (FakeRedu fake = new FakeRedu()) {
            fake.edit(f -> f.spendCaps = true);
            ReduClient client = Support.client(fake);
            ReadmeExamples.enabled(client);
            assertEquals("https://console.redu.cloud", ReadmeExamples.shortOptions("key").baseUrl());
            Sandbox made = ReadmeExamples.create(client);
            assertTrue(made.isPublic());
            assertNotNull(ReadmeExamples.startCreate(client));
            fake.edit(f -> f.pendingCreate = 1);
            assertNotNull(ReadmeExamples.startCreate(client));
            String id = made.id();
            ReadmeExamples.exec(client, id);
            // two outcome-unknown answers end the first exec with Ran.UNKNOWN; the repeat under its key gets the run
            fake.edit(f -> f.execPlans.add(List.of(FakeRedu.ExecStep.fail(FakeRedu.OUTCOME_UNKNOWN),
                    FakeRedu.ExecStep.fail(FakeRedu.OUTCOME_UNKNOWN), FakeRedu.ExecStep.ok())));
            ReadmeExamples.execAgain(client, id);
            assertEquals(2, fake.runsStarted); // the exec example's run, and this one's: never a second run of it
            int before = client.sandboxes().list().size();
            ReadmeExamples.shortQuickStartRun(client);
            assertEquals(before, client.sandboxes().list().size(), "the short quick start deleted its sandbox");
            ReadmeExamples.publicName(client, id);
            ReadmeExamples.terminal(client, id);
            ReadmeExamples.extend(client, id);
            ReadmeExamples.states(client, id);
            ReadmeExamples.files(client, id);
            ReadmeExamples.commands(client, id);
            ReadmeExamples.snapshots(client, id);
            assertTrue(fake.snapshots.isEmpty()); // taken, a sandbox made from it, then deleted
            assertEquals(1, client.sandboxes().list().stream().filter(s -> s.fromSnapshot() != null).count());
            fake.edit(f -> f.nextSnapshotFailure = FakeRedu.SNAPSHOT_OUTCOME_UNKNOWN);
            ReadmeExamples.snapshotOutcome(client, id);
            fake.edit(f -> f.nextSnapshotFailure = FakeRedu.SNAPSHOT_NOT_TAKEN);
            ReadmeExamples.snapshotOutcome(client, id);
            assertEquals(id, ReadmeExamples.fork(client, id).forkedFrom());
            Sandbox locked = ReadmeExamples.egress(client);
            assertEquals(EgressRule.DENY, locked.egress().defaultAction());
            EgressChange change = ReadmeExamples.changeEgress(client, locked.id());
            assertEquals(3, change.egress().rules().get(0).hosts().size());
            assertEquals(1, fake.requestsTo("PUT", "^/v1/sandboxes/" + locked.id() + "/egress$").size());
            fake.log(id, FakeRedu.obj("type", "connect", "host", "pypi.org", "port", 443),
                    FakeRedu.obj("type", "denied", "connect_seq", 1, "rule", "default"));
            ReadmeExamples.egressLog(client, id);
            Sandbox big = ReadmeExamples.size(client);
            assertEquals(2048, big.memoryMb());
            assertEquals(4, ReadmeExamples.resize(client, big.id()).vcpus());
            assertEquals(8192, ReadmeExamples.resizeRange(client, big.id()).maxMemoryMb());
            ReadmeExamples.volumes(client);
            assertEquals(1, fake.requestsTo("POST", "^/v1/sandboxes$").stream()
                    .filter(r -> r.body().path("volumes").path(0).path("mount_path").asText("").equals("/work")).count());
            // the account's longest life where no end is not offered, then no end where it is
            Sandbox longest = ReadmeExamples.lifetime(client);
            assertEquals(2592000, fake.last().body().path("timeout_s").asInt());
            assertNotNull(longest.expiresAt());
            fake.edit(f -> f.maxLifetimeDays = 0);
            Sandbox endless = ReadmeExamples.lifetime(client);
            assertEquals(0, fake.last().body().path("timeout_s").asInt());
            assertNull(endless.expiresAt());
            assertNull(endless.maxExpiresAt());
            fake.edit(f -> f.maxLifetimeDays = 30);
            SandboxLimits.FreeSandbox free = ReadmeExamples.freeSandbox(client);
            assertEquals(50, free.hoursPerMonth());
            assertTrue(free.available());
            List<Object> log = new ArrayList<>(ResizeAuditTest.records());
            log.set(12, FakeRedu.M.convertValue(ResizeAuditTest.fixture().get("withheld_13"), java.util.Map.class));
            fake.audit(big.id(), log);
            AuditChain chain = ReadmeExamples.auditLog(client, big.id());
            assertEquals(14, chain.checked());
            assertEquals(1, chain.withheld());
            assertEquals(300, ReadmeExamples.lifecycle(client, id).lifecycle().idlePauseS());
            fake.addEnded("proj-a", null, 60_000L);
            ReadmeExamples.limitsAndEnded(client);
            fake.edit(f -> f.finishBuildsOnRead = true);
            ReadmeExamples.templateBuild(client);
            assertTrue(fake.privateTemplates.isEmpty()); // built, a sandbox made from it, then deleted
            Sandbox withKey = ReadmeExamples.secrets(client);
            assertEquals(List.of(new SecretView("OPENAI_API_KEY", List.of("api.openai.com"))), withKey.secrets());
            assertTrue(fake.row(withKey.id()).sb.secrets.isEmpty()); // then removed
            fake.edit(f -> f.streams = true);
            assertTrue(ReadmeExamples.terminal(client, id) instanceof TerminalSession);
            assertTrue(ReadmeExamples.ssh(client, id).ssh().contains("websocat"));
            ReadmeExamples.errors(client, "11111111-2222-4333-8444-555555555555");
        }
    }
}
