package cloud.redu.sandbox;

import static cloud.redu.sandbox.Support.client;
import static cloud.redu.sandbox.Support.fails;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cloud.redu.sandbox.FakeRedu.Injection;
import cloud.redu.sandbox.FakeRedu.Resp;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TerminalTest {
    FakeRedu fake;
    Sandboxes sbx;
    String id;

    @BeforeEach
    void start() throws Exception {
        fake = new FakeRedu();
        sbx = client(fake).sandboxes();
        id = fake.addSandbox("proj-a", x -> x.isPublic = true).id;
    }

    @AfterEach
    void stop() {
        fake.close();
    }

    String password(int i) {
        String[] p = new String[1];
        fake.edit(f -> p[0] = f.passwords.get(i));
        return p[0];
    }

    @Test
    void openTerminal() {
        OpenedTerminal opened = sbx.openTerminal(id);
        assertEquals(OpenedTerminal.KIND_WEB, opened.kind());
        assertNull(opened.asSession());
        Terminal t = opened.asWeb();
        assertEquals(Terminal.PORT, t.port());
        assertEquals("redu", t.username());
        assertEquals(password(0), t.password());
        assertTrue(t.url().startsWith("https://terminal-x2.redu.cloud"), t.url());
        assertFalse(t.note().isEmpty());
        assertFalse(t.toString().contains(t.password()), t.toString());
        assertTrue(t.toString().contains("<redacted>"));
        assertEquals(0, fake.last().raw().length);
        assertEquals("", fake.last().header("Idempotency-Key"));
        Terminal again = (Terminal) sbx.openTerminal(id);
        assertEquals(t.url(), again.url());
        assertEquals(password(1), again.password());
    }

    @Test
    void openTerminalPendingKeepsThePasswordOfThe202() {
        fake.edit(f -> f.pendingTermOpen = 2);
        Terminal t = sbx.openTerminal(id).asWeb();
        assertEquals(password(0), t.password());
        assertEquals("redu", t.username());
        assertNotNull(t.url());
        assertFalse(t.note().isEmpty());
    }

    @Test
    void startOpenTerminalHandsBackPasswordAndWorkflowId() {
        fake.edit(f -> f.pendingTermOpen = 1);
        Started<OpenedTerminal> s = sbx.startOpenTerminal(id);
        assertFalse(s.isDone());
        assertEquals("sandbox-terminal-" + id, s.pending().workflowId());
        assertEquals(OpenedTerminal.KIND_WEB, s.pending().kind());
        assertEquals(password(0), s.pending().password());
        assertFalse(s.pending().toString().contains(password(0)));
        assertFalse(s.toString().contains(password(0)));
        RequestState st = sbx.waitForRequest(s.pending().workflowId(), null);
        assertEquals(RequestKind.TERMINAL, st.kind());
        assertNull(st.terminal().password());
    }

    @Test
    void openTerminalRefusals() {
        String priv = fake.addSandbox("proj-a", null).id;
        assertEquals("sandbox_not_public", fails(() -> sbx.openTerminal(priv)).code());
        fake.edit(f -> f.pendingTermOpen = 5);
        sbx.startOpenTerminal(id);
        ReduException e = fails(() -> sbx.openTerminal(id));
        assertEquals(409, e.status());
        assertEquals("terminal_busy", e.code());
        assertTrue(e.hint().contains("sandbox-terminal-" + id));
    }

    @Test
    void openTerminalFailureAfter202() {
        fake.edit(f -> {
            f.pendingTermOpen = 1;
            f.nextTerminalFailure = FakeRedu.TERMINAL_NOT_STARTED;
        });
        ReduException e = fails(() -> sbx.openTerminal(id));
        assertEquals(502, e.status());
        assertEquals("terminal_not_started", e.code());
        assertEquals("sandbox-terminal-" + id, e.workflowId());
    }

    @Test
    void terminalUnexpectedAnswerHoldsNoPassword() {
        fake.inject(Injection.on("POST", "/terminal$")
                .respond(Resp.json(201, Map.of("password", "secret-pw-1", "nope", true))));
        ReduException e = fails(() -> sbx.openTerminal(id));
        assertEquals(ReduException.UNEXPECTED_ANSWER, e.code());
        assertNull(e.details());
        assertFalse(e.toString().contains("secret-pw-1"));

        fake.edit(f -> f.pendingTermOpen = 1);
        String wf = sbx.startOpenTerminal(id).pending().workflowId();
        fake.inject(Injection.on("GET", "/requests/")
                .respond(Resp.json(201, Map.of("password", "secret-pw-2", "nope", true))));
        ReduException r = fails(() -> sbx.getRequest(wf));
        assertEquals(ReduException.UNEXPECTED_ANSWER, r.code());
        assertNull(r.details());
        assertEquals(wf, r.workflowId());
        assertFalse(r.toString().contains("secret-pw-2"));
    }

    @Test
    void closeTerminal() {
        Terminal t = sbx.openTerminal(id).asWeb();
        TerminalClosed c = sbx.closeTerminal(id);
        assertEquals(TerminalClosed.STOPPED, c.terminal());
        assertTrue(c.stopped());
        assertEquals(t.dnsId(), c.dnsId());
        assertNull(c.hint());
        TerminalClosed none = sbx.closeTerminal(id);
        assertEquals(TerminalClosed.NONE, none.terminal());
        assertFalse(none.stopped());
        assertNull(none.dnsId());
    }

    @Test
    void closeTerminalPending() {
        sbx.openTerminal(id);
        fake.edit(f -> f.pendingTermClose = 2);
        TerminalClosed c = sbx.closeTerminal(id);
        assertTrue(c.stopped());
        assertEquals(3, fake.requestsTo("GET", "/requests/sandbox-terminal-").size());
    }

    @Test
    void closeTerminalOnAPausedSandboxIsNotStoppedWithItsHint() {
        sbx.openTerminal(id);
        sbx.pause(id);
        TerminalClosed c = sbx.closeTerminal(id);
        assertEquals(TerminalClosed.NOT_STOPPED, c.terminal());
        assertFalse(c.stopped());
        assertFalse(c.hint().isEmpty());
    }

    @Test
    void requestKindOf() {
        String u = "11111111-2222-4333-8444-555555555555";
        assertEquals(RequestKind.CREATE, RequestKind.of("sandbox-create-" + u));
        assertEquals(RequestKind.DELETE, RequestKind.of("sandbox-delete-" + u + "-" + u));
        assertEquals(RequestKind.ADD_PUBLIC_NAME, RequestKind.of("sandbox-dns-add-" + u + "-8000"));
        assertEquals(RequestKind.REMOVE_PUBLIC_NAME, RequestKind.of("sandbox-dns-remove-" + u + "-1-" + u));
        assertEquals(RequestKind.TERMINAL, RequestKind.of("SANDBOX-TERMINAL-" + u));
        assertEquals(RequestKind.EXTEND, RequestKind.of("sandbox-extend-" + u + "-" + u));
        assertEquals(RequestKind.STATE_CHANGE, RequestKind.of("sandbox-state-" + u));
        assertNull(RequestKind.of("sandbox-list-x"));
        assertEquals(40, RequestKind.CREATE.limit().toMinutes());
        assertEquals(35, RequestKind.STATE_CHANGE.limit().toMinutes());
    }
}
