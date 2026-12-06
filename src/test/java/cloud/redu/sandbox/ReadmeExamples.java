package cloud.redu.sandbox;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Every java block of docs/reference.md, in its order, between "readme:begin" and "readme:end" comments, and every
 * java block of README.md, in its order, between "short:begin" and "short:end" comments. ReadmeTest checks
 * that the README holds exactly these blocks, so the README's code is compiled with the tests; it runs every example
 * that needs no real credential against the fake. In the blocks, client is a ReduClient and id is a sandbox's id.
 */
final class ReadmeExamples {
    private ReadmeExamples() {
    }

    /** The README's quick start. Compiled only: it reads REDU_API_KEY and calls production. */
    static void shortQuickStart() {
        // short:begin
        ReduClient client = ReduClient.builder().build(); // reads REDU_API_KEY
        Sandboxes sandboxes = client.sandboxes();

        Sandbox sb = sandboxes.create(CreateSandboxInput.of("ubuntu-node"));
        try {
            ExecOutcome out = sandboxes.exec(sb.id(), ExecInput.command("echo hello"));
            System.out.println(out.exitCode() + " " + out.stdout());

            sandboxes.writeFile(sb.id(), "/tmp/note.txt", "hi".getBytes(StandardCharsets.UTF_8));
            System.out.println(new String(sandboxes.readFile(sb.id(), "/tmp/note.txt"), StandardCharsets.UTF_8));
        } finally {
            sandboxes.delete(sb.id());
        }
        // short:end
    }

    /** The README's quick start without its first line (the client comes from the test), run against the fake. */
    static void shortQuickStartRun(ReduClient client) {
        // short-run:begin
        Sandboxes sandboxes = client.sandboxes();

        Sandbox sb = sandboxes.create(CreateSandboxInput.of("ubuntu-node"));
        try {
            ExecOutcome out = sandboxes.exec(sb.id(), ExecInput.command("echo hello"));
            System.out.println(out.exitCode() + " " + out.stdout());

            sandboxes.writeFile(sb.id(), "/tmp/note.txt", "hi".getBytes(StandardCharsets.UTF_8));
            System.out.println(new String(sandboxes.readFile(sb.id(), "/tmp/note.txt"), StandardCharsets.UTF_8));
        } finally {
            sandboxes.delete(sb.id());
        }
        // short-run:end
    }

    /** The README's options (built only, never used to call). */
    static ReduClient shortOptions(String key) {
        // short:begin
        ReduClient client = ReduClient.builder()
                .apiKey(key)                              // default: REDU_API_KEY
                .baseUrl("https://console.redu.cloud")    // default: REDU_API_BASE, else this
                .requestTimeout(Duration.ofSeconds(120))
                .maxRateLimitRetries(2)
                .build();
        // short:end
        return client;
    }

    /** Compiled only: it reads REDU_API_KEY and calls production. */
    static void quickStart() {
        // readme:begin
        ReduClient client = ReduClient.builder().apiKey(System.getenv("REDU_API_KEY")).build();
        Sandboxes sandboxes = client.sandboxes();

        Sandbox sb = sandboxes.create(CreateSandboxInput.of("ubuntu-node").timeoutS(600));
        try {
            ExecOutcome out = sandboxes.exec(sb.id(), ExecInput.command("node -v"));
            System.out.println(out.exitCode() + " " + out.stdout());
        } finally {
            sandboxes.delete(sb.id());
        }
        // readme:end
    }

    static String fetchAccessToken() {
        return "token";
    }

    static String loadOpenAiKey() {
        return "sk-test-readme-0123456789";
    }

    static String readPublicKey() {
        return LifecycleTemplatesSecretsSshTest.KEY;
    }

    /** Compiled only: it reads the environment. */
    static void credentials() {
        // readme:begin
        ReduClient fromEnv = ReduClient.builder().build(); // REDU_API_KEY, and REDU_API_BASE when it is set
        ReduClient withSession = ReduClient.builder()
                .tokenSource(() -> fetchAccessToken()) // your sign-in's current access token, asked per request
                .build();
        // readme:end
    }

    static void enabled(ReduClient client) {
        // readme:begin
        boolean on = client.sandboxesEnabled();
        // readme:end
    }

    static Sandbox create(ReduClient client) {
        // readme:begin
        Sandbox sb = client.sandboxes().create(CreateSandboxInput.of("ubuntu-node") // a name or id from templates()
                .name("build-42")
                .timeoutS(3600)                   // seconds, see "Lifetime and no end"; deleted by itself at its end
                .env(Map.of("NODE_ENV", "test"))
                .isPublic(true)                   // it can then have public names and a web terminal
                .maxSpend(2.0));                  // GBP: see "Spend cap"
        // readme:end
        return sb;
    }

    static Sandbox startCreate(ReduClient client) {
        // readme:begin
        Started<Sandbox> started = client.sandboxes().startCreate(CreateSandboxInput.of("ubuntu-node"), null);
        Sandbox sb = started.isDone()
                ? started.value()
                : client.sandboxes().waitForRequest(started.pending().workflowId(), null).sandbox();
        // readme:end
        return sb;
    }

    static Sandbox size(ReduClient client) {
        // readme:begin
        Sandbox big = client.sandboxes().create(CreateSandboxInput.of("ubuntu-node").vcpus(2).memoryMb(2048).diskGb(8));
        System.out.println(big.vcpus() + " vCPUs, " + big.memoryMb() + " MB"); // 2 vCPUs, 2048 MB
        // readme:end
        return big;
    }

    static void volumes(ReduClient client) {
        // readme:begin
        Sandbox work = client.sandboxes().create(CreateSandboxInput.of("ubuntu-node")
                .volumes(VolumeMount.of("6a0e3c43-0d7e-4b8e-9b1f-2a6f5f1b9c01").mountPath("/work"))); // GET /v1/volumes/list
        SandboxVolume v = work.volumes().get(0);
        System.out.println(v.mountPath() + " " + v.status()); // /work attached
        client.sandboxes().delete(work.id()); // the volume is unmounted and detached, and keeps its data
        // readme:end
    }

    static Sandbox lifetime(ReduClient client) {
        // readme:begin
        SandboxLimits limits = client.sandboxes().limits();
        CreateSandboxInput in = CreateSandboxInput.of("ubuntu-node");
        if (Boolean.TRUE.equals(limits.noEnd())) {
            in.timeoutS(Sandboxes.NO_END);      // no end: it runs until it is deleted
        } else if (limits.maxLifetimeS() != null) {
            in.timeoutS(limits.maxLifetimeS()); // the longest this account may give
        }
        Sandbox sb = client.sandboxes().create(in);
        System.out.println(sb.expiresAt() == null ? "no end" : sb.expiresAt());
        // readme:end
        return sb;
    }

    static SandboxLimits.FreeSandbox freeSandbox(ReduClient client) {
        // readme:begin
        SandboxLimits.FreeSandbox free = client.sandboxes().limits().freeSandbox(); // null: redu does not say
        if (free != null) {
            System.out.println(free.available() + " " + free.hoursUsed() + " of " + free.hoursPerMonth() + " hours used, "
                    + free.hoursLeft() + " left until " + free.resetsAt());
        }
        // readme:end
        return free;
    }

    static void exec(ReduClient client, String id) {
        // readme:begin
        ExecOutcome out = client.sandboxes().exec(id, ExecInput.argv("node", "-e", "console.log(1 + 1)")
                .env(Map.of("A", "1"))
                .cwd("/root")
                .stdin("...")
                .timeoutMs(30000)); // 1000 to 30000
        if (out.exitCode() != null) { // null when a signal ended it (out.signal())
            System.out.println(out.exitCode() + " " + out.stdout() + out.stderr());
        }
        System.out.println(out.durationMs() + " " + out.idempotencyKey() + " " + out.attempts());
        // readme:end
    }

    static void execAgain(ReduClient client, String id) {
        // readme:begin
        ExecInput hi = ExecInput.command("echo hi");
        try {
            client.sandboxes().exec(id, hi);
        } catch (ReduException e) {
            if (e.ran() != Ran.UNKNOWN) {
                throw e;
            }
            client.sandboxes().exec(id, hi, new ExecOptions().idempotencyKey(e.idempotencyKey()));
        }
        // readme:end
    }

    static void publicName(ReduClient client, String id) {
        // readme:begin
        client.sandboxes().exec(id, ExecInput.command(
                "nohup python3 -m http.server 8000 --bind 0.0.0.0 > /tmp/http.log 2>&1 &"));
        PublicName name = client.sandboxes().addPublicName(id, PublicNameInput.port(8000));
        System.out.println(name.url()); // https://...redu.cloud
        client.sandboxes().removePublicName(id, name.id());
        // readme:end
    }

    static OpenedTerminal terminal(ReduClient client, String id) {
        // readme:begin
        OpenedTerminal t = client.sandboxes().openTerminal(id, new TerminalInput().cols(120).rows(40), null);
        if (t instanceof TerminalSession session) {
            System.out.println(session.url() + " " + session.protocol()); // open within 60 s, once, with your client
        } else if (t instanceof Terminal web) {
            System.out.println(web.url() + " " + web.username() + " " + web.password()); // answered only now
        }
        TerminalClosed closed = client.sandboxes().closeTerminal(id);
        System.out.println(closed.terminal() + " " + closed.platformTerminals()); // web: stopped; websocket: ended
        // readme:end
        return t;
    }

    static void extend(ReduClient client, String id) {
        // readme:begin
        ExtendedSandbox x = client.sandboxes().extend(id, 7200); // seconds from now, or Sandboxes.NO_END
        System.out.println(x.expiresAt() + " " + x.previousExpiresAt() + " " + x.extended() + " " + x.capped());
        // readme:end
    }

    static void states(ReduClient client, String id) {
        // readme:begin
        client.sandboxes().pause(id);   // CPUs stop, memory kept: no CPU charge
        client.sandboxes().suspend(id); // memory saved and freed: no memory charge
        SandboxState r = client.sandboxes().resume(id);
        System.out.println(r.status() + " " + r.from()); // running disk
        // readme:end
    }

    static void files(ReduClient client, String id) throws Exception {
        // readme:begin
        Sandboxes s = client.sandboxes();
        s.writeFile(id, "/root/app/main.py", "print('hi')\n".getBytes(StandardCharsets.UTF_8),
                new WriteFileOptions().mode("644"));
        byte[] data = s.readFile(id, "/root/app/main.py"); // at most 8 MiB
        ByteArrayOutputStream buf = new ByteArrayOutputStream(); // any OutputStream: a file, a digest
        long n = s.readLargeFile(id, "/root/app/main.py", buf); // any size, 8 MiB per request
        s.readFileRanges(id, "/root/app/main.py", part ->
                System.out.println(part.offset() + " " + part.data().length + " " + part.size())); // -1: unknown
        // readme:end
    }

    static void commands(ReduClient client, String id) {
        // readme:begin
        Sandboxes s = client.sandboxes();
        StartedCommand cmd = s.startCommand(id, CommandInput.command("npm run build").cwd("/root/app"));
        s.followCommand(id, cmd.id(), o -> System.out.print(o.stdout()));
        CommandEnd end = s.waitForCommand(id, cmd.id()); // or all of it at the end
        System.out.println(end.command().exitCode() + " " + end.stdout() + " " + end.stdoutLost());
        s.stopCommand(id, cmd.id(), Sandboxes.SIGNAL_KILL); // null sends TERM
        // readme:end
    }

    static void snapshots(ReduClient client, String id) {
        // readme:begin
        Sandboxes s = client.sandboxes();
        SandboxSnapshot snap = s.takeSnapshot(id, "before-upgrade"); // its files, memory and running programs
        Sandbox again = s.create(CreateSandboxInput.fromSnapshot(snap.id()).name("from-snapshot"));
        List<SandboxSnapshot> all = s.listSnapshots(); // oldest first, each with its status
        s.deleteSnapshot(snap.id()); // sandboxes made from it keep running
        // readme:end
    }

    static void snapshotOutcome(ReduClient client, String id) {
        // readme:begin
        try {
            client.sandboxes().takeSnapshot(id);
        } catch (ReduException e) {
            if (e.is(SandboxErrorCodes.SNAPSHOT_OUTCOME_UNKNOWN)) {
                System.out.println(client.sandboxes().listSnapshots().size()); // it may exist: look first
            } else if (!e.is(SandboxErrorCodes.SNAPSHOT_NOT_TAKEN)) {
                throw e;
            }
        }
        // readme:end
    }

    static ResizedSandbox resize(ReduClient client, String id) {
        // readme:begin
        ResizedSandbox r = client.sandboxes().resize(id, new ResizeInput().vcpus(4).memoryMb(4096));
        System.out.println(r.from().vcpus() + " to " + r.to().vcpus() + " vCPUs, GBP " + r.price().busyPerHour()
                + " an hour busy");
        // readme:end
        return r;
    }

    static SandboxResizeRange resizeRange(ReduClient client, String id) {
        // readme:begin
        SandboxResizeRange range = client.sandboxes().get(id).resizeRange(); // null: the general bounds apply
        if (range != null) {
            System.out.println(range.minVcpus() + " to " + range.maxVcpus() + " vCPUs, up to " + range.maxMemoryMb() + " MB");
            System.out.println(range.allows(2, 2048) ? "inside" : "outside"); // inside
        }
        // readme:end
        return range;
    }

    static Sandbox fork(ReduClient client, String id) {
        // readme:begin
        Sandbox copy = client.sandboxes().fork(id, new ForkInput().name("try-2").timeoutS(600));
        System.out.println(copy.id() + " " + copy.forkedFrom()); // a new sandbox, running; forkedFrom is id
        // readme:end
        return copy;
    }

    static Sandbox egress(ReduClient client) {
        // readme:begin
        EgressPolicy egress = EgressPolicy.denyByDefault() // a connection no rule matches is refused
                .rule(EgressRule.allowHosts("pypi.org", "*.pythonhosted.org").onPorts(443))
                .rule(EgressRule.allowCidrs("198.51.100.0/24").onPortRange(5432, 5433));
        Sandbox sb = client.sandboxes().create(CreateSandboxInput.of("ubuntu-node").egress(egress));
        System.out.println(sb.egress().defaultAction() + " " + sb.egress().rules().size()); // deny 2
        // readme:end
        return sb;
    }

    static EgressChange changeEgress(ReduClient client, String id) {
        // readme:begin
        EgressChange change = client.sandboxes().changeEgress(id, EgressPolicy.denyByDefault()
                .rule(EgressRule.allowHosts("pypi.org", "*.pythonhosted.org", "registry.npmjs.org").onPorts(443)));
        System.out.println(change.egress().rules().get(0).hosts().size() + " hosts, " + change.connectionsClosed()
                + " connections closed");
        // readme:end
        return change;
    }

    static void egressLog(ReduClient client, String id) {
        // readme:begin
        Sandboxes s = client.sandboxes();
        EgressLog page = s.egressLog(id, 0, 100); // one page: from the start, at most 100 events
        long next = s.readEgressLog(id, e -> System.out.println(e.type() + " " + e.host() + " " + e.port()));
        s.readEgressLog(id, new EgressLogOptions().since(next), e -> System.out.println(e.type())); // what came after
        // readme:end
    }

    static AuditChain auditLog(ReduClient client, String id) {
        // readme:begin
        AuditChain chain = new AuditChain();
        long next = client.sandboxes().readAuditLog(id, chain::add); // AuditChainException where the chain breaks
        System.out.println(chain.checked() + " records checked, " + chain.withheld() + " withheld, read on from " + next);
        // readme:end
        return chain;
    }

    static LifecycleChanged lifecycle(ReduClient client, String id) {
        // readme:begin
        SandboxLifecycle l = client.sandboxes().getLifecycle(id);
        System.out.println(l.idlePauseS() + " " + l.expiresAt() + " " + l.maxExpiresAt() + " " + l.spend() + " "
                + l.maxSpend());
        LifecycleChanged after = client.sandboxes().setLifecycle(id, new LifecycleInput()
                .idlePauseS(300) // paused after 5 minutes without activity; 0 never pauses it
                .maxSpend(5.0)   // GBP, above what it has cost so far; removeMaxSpend() removes the cap
                .timeoutS(7200)); // as extend does
        System.out.println(after.changed().idlePauseS() + " " + after.changed().maxSpend() + " "
                + after.changed().expiresAt());
        // readme:end
        return after;
    }

    static void limitsAndEnded(ReduClient client) {
        // readme:begin
        SandboxLimits limits = client.sandboxes().limits();
        System.out.println(limits.available().vcpus() + " vCPUs left, " + limits.used().sandboxes() + " sandboxes");

        EndedSandboxPage page = client.sandboxes().listEnded(new EndedListOptions().limit(20));
        while (true) {
            for (EndedSandbox e : page.sandboxes()) {
                System.out.println(e.id() + " " + e.endedAt() + " " + e.endReason() + " " + e.spend());
            }
            if (page.nextCursor() == null) {
                break;
            }
            page = client.sandboxes().listEnded(new EndedListOptions().limit(20).cursor(page.nextCursor()));
        }
        // readme:end
    }

    static void templateBuild(ReduClient client) throws Exception {
        // readme:begin
        Sandboxes s = client.sandboxes();
        TemplateBuild build = s.buildTemplate(TemplateBuildInput.of("my-python", "python:3.12").memoryMb(2048));
        build = s.getTemplateBuild(build.id()); // with its log
        while (!build.isEnded()) {
            Thread.sleep(15_000);
            build = s.getTemplateBuild(build.id());
        }
        if (build.templateId() != null) {
            Sandbox sb = s.create(CreateSandboxInput.of(build.templateId())); // a sandbox of your own template
            System.out.println(sb.id() + " " + sb.template()); // ... my-python
            s.delete(sb.id());
            s.deleteTemplate(build.templateId()); // its storage charge ends
        }
        // readme:end
    }

    static Sandbox secrets(ReduClient client) {
        // readme:begin
        Sandbox withKey = client.sandboxes().create(CreateSandboxInput.of("ubuntu-node")
                .secrets(SecretInput.of("OPENAI_API_KEY", loadOpenAiKey(), "api.openai.com")));
        System.out.println(withKey.secrets()); // names and hosts, never a value
        client.sandboxes().setSecrets(withKey.id(), List.of()); // replaces them all, values included; empty: none
        client.sandboxes().removeSecrets(withKey.id());
        // readme:end
        return withKey;
    }

    static SshSession ssh(ReduClient client, String id) {
        // readme:begin
        Sandboxes s = client.sandboxes();
        SandboxSsh ssh = s.addSshKey(id, readPublicKey()); // the one line of your .pub file
        System.out.println(ssh.connect().sshConfig() + ssh.knownHosts()); // for ~/.ssh/config and ~/.ssh/known_hosts
        SshSession once = s.openSsh(id);
        System.out.println(once.ssh()); // a ready ssh command for one connection, within 60 seconds
        s.removeSshKey(id, ssh.keys().get(0).fingerprint());
        s.removeAllSshKeys(id); // the SSH server stops, and its sessions through the platform end
        // readme:end
        return once;
    }

    static void errors(ReduClient client, String id) {
        // readme:begin
        try {
            client.sandboxes().get(id);
        } catch (ReduException e) {
            if (!e.is("sandbox_not_found")) {
                throw e;
            }
            System.out.println(e.status() + " " + e.reduMessage() + " " + e.hint()); // 404, and redu's sentences
        }
        // readme:end
    }

    /** Compiled only: it reads REDU_API_KEY. */
    static void options() {
        // readme:begin
        ReduClient client = ReduClient.builder()
                .apiKey(System.getenv("REDU_API_KEY"))
                .baseUrl("https://console.redu.cloud")
                .httpClient(HttpClient.newHttpClient())
                .requestTimeout(Duration.ofSeconds(120)) // one HTTP request; redu holds one up to about 40 s
                .pollInterval(Duration.ofSeconds(5))     // between reads of a request that answered 202
                .maxRateLimitRetries(2)
                .userAgent("my-agent/1.0")
                .build();
        // readme:end
    }
}
