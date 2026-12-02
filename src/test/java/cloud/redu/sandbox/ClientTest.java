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
import cloud.redu.sandbox.FakeRedu.Resp;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ClientTest {
    FakeRedu fake;

    @BeforeEach
    void start() throws Exception {
        fake = new FakeRedu();
    }

    @AfterEach
    void stop() {
        fake.close();
    }

    @Test
    void apiKeyIsSentAsBearer() {
        client(fake).sandboxes().list();
        FakeRedu.Seen r = fake.last();
        assertEquals("Bearer " + FakeRedu.KEY_OK, r.header("Authorization"));
        assertEquals("redu-sandbox-sdk-java/" + ReduClient.VERSION, r.header("User-Agent"));
        assertEquals("application/json", r.header("Accept"));
        assertEquals("", r.header("Idempotency-Key"));
    }

    @Test
    void tokenSourceIsAskedForEachRequest() {
        AtomicInteger asked = new AtomicInteger();
        ReduClient c = Support.builder(fake).tokenSource(() -> {
            asked.incrementAndGet();
            return FakeRedu.SESSION_TOKEN;
        }).build();
        c.sandboxes().list();
        c.sandboxes().templates();
        assertEquals(2, asked.get());
        assertEquals("Bearer session-token", fake.last().header("Authorization"));
        ReduClient fixed = Support.builder(fake).token(FakeRedu.SESSION_TOKEN).build();
        assertEquals(0, fixed.sandboxes().list().size());
    }

    @Test
    void aTokenSourceThatFailsIsNotARequest() {
        ReduClient c = Support.builder(fake).tokenSource(() -> "").build();
        assertThrows(IllegalStateException.class, () -> c.sandboxes().list());
        assertEquals(0, fake.seenCount());
    }

    @Test
    void credentialsAreCheckedBeforeAnyRequest() {
        assertThrows(IllegalStateException.class, () -> Support.builder(fake).build());
        assertThrows(IllegalStateException.class,
                () -> Support.builder(fake).apiKey(FakeRedu.KEY_OK).token("t").build());
        assertThrows(IllegalArgumentException.class, () -> Support.builder(fake).apiKey(""));
        assertThrows(IllegalArgumentException.class, () -> Support.builder(fake).token(""));
        assertThrows(IllegalStateException.class,
                () -> Support.builder(fake).apiKey(FakeRedu.KEY_OK).baseUrl("console.redu.cloud").build());
        assertThrows(IllegalArgumentException.class, () -> Support.builder(fake).pollInterval(Duration.ofSeconds(-1)));
        assertThrows(IllegalArgumentException.class, () -> Support.builder(fake).maxRateLimitRetries(-1));
        assertEquals(0, fake.seenCount());
    }

    @Test
    void environmentDefaults() {
        Map<String, String> env = Map.of("REDU_API_KEY", FakeRedu.KEY_OK, "REDU_API_BASE", fake.url() + "/");
        ReduClient c = ReduClient.builder().env(env::get).pollInterval(Duration.ofMillis(5)).build();
        assertEquals(fake.url(), c.baseUrl());
        c.sandboxes().list();
        assertEquals("Bearer " + FakeRedu.KEY_OK, fake.last().header("Authorization"));
        ReduClient d = ReduClient.builder().env(Map.of("REDU_API_KEY", "k")::get).build();
        assertEquals(ReduClient.DEFAULT_BASE_URL, d.baseUrl());
    }

    @Test
    void timingDefaultsAreTheGoClients() throws Exception {
        // A 202 is read every 5 s, one request may take 120 s, and a 429 rate_limited is sent again twice.
        assertEquals(Duration.ofSeconds(5), ReduClient.DEFAULT_POLL_INTERVAL);
        assertEquals(Duration.ofSeconds(120), ReduClient.DEFAULT_REQUEST_TIMEOUT);
        ReduClient d = ReduClient.builder().env(Map.of("REDU_API_KEY", "k")::get).build();
        java.lang.reflect.Field f = ReduClient.class.getDeclaredField("transport");
        f.setAccessible(true);
        Transport t = (Transport) f.get(d);
        assertEquals(Duration.ofSeconds(5), t.pollInterval);
        assertEquals(Duration.ofSeconds(120), t.requestTimeout);
        assertEquals(2, t.maxRateLimitRetries);
    }

    @Test
    void unknownApiKeyIsUnauthorized() {
        ReduException e = fails(() -> client(fake, FakeRedu.KEY_NOPE).sandboxes().list());
        assertEquals(401, e.status());
        assertEquals("unauthorized", e.code());
        assertEquals("Invalid API Key", e.reduMessage());
        assertEquals("redu: Invalid API Key (unauthorized, HTTP 401)", e.getMessage());
    }

    @Test
    void refusedTokenIsPlainTextForbidden() {
        ReduClient c = Support.builder(fake).token("expired").build();
        ReduException e = fails(() -> c.sandboxes().list());
        assertEquals(403, e.status());
        assertEquals("forbidden", e.code());
        assertEquals("Access denied", e.reduMessage());
    }

    @Test
    void insufficientScopeKeepsDetails() {
        ReduException e = fails(() -> client(fake, FakeRedu.KEY_STAR).sandboxes().list());
        assertEquals(403, e.status());
        assertEquals("insufficient_scope", e.code());
        assertEquals("sandbox:list", e.details().get("required_scope").asText());
        assertEquals("*", e.details().get("granted_scopes").get(0).asText());
        assertFalse(e.hint().isEmpty());
    }

    @Test
    void previewNotAdmitted() {
        ReduException e = fails(() -> client(fake, FakeRedu.KEY_CLOSED).sandboxes().templates());
        assertEquals(403, e.status());
        assertEquals("sandboxes_not_available", e.code());
    }

    @Test
    void validationErrorKeepsIssues() {
        ReduException e = fails(() -> client(fake).sandboxes().get("not-a-uuid"));
        assertEquals(400, e.status());
        assertEquals("validation_error", e.code());
        assertTrue(e.details().isArray());
        assertEquals("id", e.details().get(0).get("path").get(0).asText());
    }

    @Test
    void proxyPageIsBadGatewayWithOurSentence() {
        fake.inject(Injection.on("GET", "^/v1/sandboxes$").times(3).respond(proxyPage(502)));
        ReduException e = fails(() -> client(fake).sandboxes().list());
        assertEquals(502, e.status());
        assertEquals("bad_gateway", e.code());
        assertTrue(e.reduMessage().contains("without its own error body"), e.reduMessage());
        assertEquals(3, fake.requestsTo("GET", "^/v1/sandboxes$").size());
    }

    @Test
    void envelopeWithoutCodeGetsStatusCode() {
        fake.inject(Injection.on("GET", "^/v1/sandboxes$")
                .respond(Resp.json(409, Map.of("error", Map.of("message", "no code here")))));
        ReduException e = fails(() -> client(fake).sandboxes().list());
        assertEquals("conflict", e.code());
        assertEquals("no code here", e.reduMessage());
        fake.inject(Injection.on("GET", "^/v1/sandboxes$")
                .respond(Resp.json(418, Map.of("error", Map.of("code", "", "message", "tea")))));
        assertEquals("error", fails(() -> client(fake).sandboxes().list()).code());
    }

    @Test
    void rateLimitedIsSentAgainAfterRetryAfter() {
        fake.inject(Injection.on("GET", "templates").respond(envelope(429, "rate_limited", "Slow down.")
                .header("Retry-After", "0")));
        assertEquals(1, client(fake).sandboxes().templates().size());
        assertEquals(2, fake.requestsTo("GET", "templates").size());
    }

    @Test
    void rateLimitPastRetriesOrLongRetryAfterIsReturned() {
        fake.inject(Injection.on("GET", "templates").times(5).respond(envelope(429, "rate_limited", "Slow down.")
                .header("Retry-After", "0")));
        ReduClient c = Support.builder(fake).apiKey(FakeRedu.KEY_OK).maxRateLimitRetries(1).build();
        ReduException e = fails(() -> c.sandboxes().templates());
        assertEquals(429, e.status());
        assertEquals("rate_limited", e.code());
        assertEquals(2, fake.requestsTo("GET", "templates").size());

        fake.edit(f -> f.injections.clear());
        fake.inject(Injection.on("GET", "^/v1/sandboxes$").respond(envelope(429, "rate_limited", "Slow down.")
                .header("Retry-After", "120")));
        ReduException l = fails(() -> client(fake).sandboxes().list());
        assertEquals(Duration.ofSeconds(120), l.retryAfter().orElseThrow());
        assertEquals(1, fake.requestsTo("GET", "^/v1/sandboxes$").size());

        String date = ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(300).format(DateTimeFormatter.RFC_1123_DATE_TIME);
        fake.inject(Injection.on("GET", "^/v1/sandboxes$").respond(envelope(429, "rate_limited", "Slow down.")
                .header("Retry-After", date)));
        Duration d = fails(() -> client(fake).sandboxes().list()).retryAfter().orElseThrow();
        assertTrue(d.getSeconds() > 250 && d.getSeconds() <= 300, d.toString());
    }

    @Test
    void capabilitiesAndSandboxesEnabled() {
        assertTrue(client(fake).sandboxesEnabled());
        assertFalse(client(fake, FakeRedu.KEY_CLOSED).sandboxesEnabled());
        assertEquals("redu.cloud", client(fake).capabilities().get("service").asText());
    }

    @Test
    void requestTimeoutIsNetworkError() {
        fake.inject(Injection.on("GET", "templates").times(3).delay(1500));
        ReduClient c = Support.builder(fake).apiKey(FakeRedu.KEY_OK).requestTimeout(Duration.ofMillis(200)).build();
        ReduException e = fails(() -> c.sandboxes().templates());
        assertEquals(0, e.status());
        assertEquals(ReduException.NETWORK_ERROR, e.code());
        assertEquals("No answer from redu within 200ms.", e.reduMessage());
        assertNotNull(e.getCause());
    }

    @Test
    void anInterruptedThreadIsCanceledAndKeepsItsFlag() {
        Thread.currentThread().interrupt();
        ReduException e = fails(() -> client(fake).sandboxes().list());
        assertTrue(Thread.interrupted());
        assertEquals(ReduException.CANCELED, e.code());
        assertEquals(0, e.status());
        assertEquals(0, fake.seenCount());
    }

    @Test
    void anInterruptDuringARequestIsCanceled() throws Exception {
        fake.inject(Injection.on("GET", "templates").delay(3000));
        ReduException[] got = new ReduException[1];
        Thread th = new Thread(() -> {
            try {
                client(fake).sandboxes().templates();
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
    }

    @Test
    void unexpectedAnswer() {
        fake.inject(Injection.on("GET", "^/v1/sandboxes$").respond(Resp.json(200, Map.of("nope", 1))));
        ReduException e = fails(() -> client(fake).sandboxes().list());
        assertEquals(ReduException.UNEXPECTED_ANSWER, e.code());
        assertEquals(200, e.status());
        assertEquals(1, e.details().get("nope").asInt());

        fake.inject(Injection.on("GET", "templates").respond(Resp.text(200, "text/html", "<html>login</html>")));
        ReduException t = fails(() -> client(fake).sandboxes().templates());
        assertEquals(ReduException.UNEXPECTED_ANSWER, t.code());
        assertNull(t.details());
    }
}
