package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** Sends requests and turns answers into values or {@link ReduException}. */
final class Transport {
    /** The longest Retry-After the client waits out by itself; a longer one is returned. */
    static final Duration MAX_RETRY_AFTER = Duration.ofSeconds(60);
    /** What the client reads of one answer at most. */
    static final int MAX_BODY = 32 << 20;

    /** Cuts an answer whose body stalls past the request timeout: one daemon thread for every client. */
    private static final ScheduledThreadPoolExecutor WATCHDOG = watchdog();

    private static ScheduledThreadPoolExecutor watchdog() {
        ScheduledThreadPoolExecutor ex = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "redu-sandbox-sdk-request-timeout");
            t.setDaemon(true);
            return t;
        });
        ex.setRemoveOnCancelPolicy(true);
        return ex;
    }

    final String apiKey;
    final Supplier<String> tokenSource;
    final String baseUrl;
    final HttpClient http;
    final Duration requestTimeout;
    final Duration pollInterval;
    final int maxRateLimitRetries;
    final String userAgent;

    Transport(String apiKey, Supplier<String> tokenSource, String baseUrl, HttpClient http, Duration requestTimeout,
            Duration pollInterval, int maxRateLimitRetries, String userAgent) {
        this.apiKey = apiKey;
        this.tokenSource = tokenSource;
        this.baseUrl = baseUrl;
        this.http = http;
        this.requestTimeout = requestTimeout;
        this.pollInterval = pollInterval;
        this.maxRateLimitRetries = maxRateLimitRetries;
        this.userAgent = userAgent;
    }

    /** One answer of 2xx: its status, body and headers. */
    record Answer(int status, byte[] body, HttpHeaders headers) {
        String header(String name) {
            return headers.firstValue(name).orElse("");
        }
    }

    /**
     * What a request sends: JSON (Content-Type application/json), or a file's bytes as they are
     * (application/octet-stream). A null contentType sends no body. rawAnswer hands a 2xx answer's bytes back as
     * they are, instead of checking that they are JSON.
     */
    record Payload(byte[] data, String contentType, boolean rawAnswer) {
        static final Payload NONE = new Payload(null, null, false);
        static final Payload RAW_ANSWER = new Payload(null, null, true);

        static Payload json(JsonNode body) {
            if (body == null) {
                return NONE;
            }
            try {
                return new Payload(Json.MAPPER.writeValueAsBytes(body), "application/json", false);
            } catch (Exception e) {
                throw new IllegalArgumentException("redu: the request body cannot be encoded", e);
            }
        }
    }

    private String authHeader() {
        if (apiKey != null) {
            // The API reads an API key from "Authorization: Bearer <64 hex>" (and from x-api-key).
            return "Bearer " + apiKey;
        }
        String tok;
        try {
            tok = tokenSource.get();
        } catch (RuntimeException e) {
            throw new IllegalStateException("redu: the token source failed", e);
        }
        if (tok == null || tok.isEmpty()) {
            throw new IllegalStateException("redu: the token source returned no token");
        }
        return "Bearer " + tok;
    }

    static ReduException canceled(Throwable cause, String method, String path) {
        return ReduException.builder(0, ReduException.CANCELED, "The call was interrupted before it finished.")
                .request(method, path).cause(cause).build();
    }

    /** One HTTP exchange: the 2xx answer, or a ReduException (status 0 when no answer came back). */
    Answer once(String method, String path, Payload p, Map<String, String> headers) {
        if (Thread.currentThread().isInterrupted()) {
            throw canceled(new InterruptedException(), method, path);
        }
        String auth = authHeader();
        HttpRequest.Builder rb;
        try {
            rb = HttpRequest.newBuilder(URI.create(baseUrl + path));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("redu: the request cannot be made: " + e.getMessage(), e);
        }
        if (!requestTimeout.isZero()) {
            rb.timeout(requestTimeout);
        }
        rb.header("Accept", p.rawAnswer() ? "application/octet-stream, application/json" : "application/json");
        rb.header("User-Agent", userAgent);
        rb.header("Authorization", auth);
        HttpRequest.BodyPublisher pub = HttpRequest.BodyPublishers.noBody();
        if (p.contentType() != null) {
            rb.header("Content-Type", p.contentType());
            pub = HttpRequest.BodyPublishers.ofByteArray(p.data());
        }
        if (headers != null) {
            for (Map.Entry<String, String> h : headers.entrySet()) {
                rb.header(h.getKey(), h.getValue());
            }
        }
        rb.method(method, pub);
        HttpResponse<InputStream> res;
        byte[] data;
        long started = System.nanoTime();
        // HttpRequest.timeout ends at the answer's headers. The body is bounded here, so that a body that stalls
        // after its headers is cut at the same request timeout. bodyState: 0 reading, 1 read, 2 cut.
        AtomicInteger bodyState = new AtomicInteger();
        try {
            res = http.send(rb.build(), HttpResponse.BodyHandlers.ofInputStream());
            InputStream in = res.body();
            ScheduledFuture<?> watchdog = null;
            if (!requestTimeout.isZero()) {
                long left = requestTimeout.toNanos() - (System.nanoTime() - started);
                watchdog = WATCHDOG.schedule(() -> {
                    if (bodyState.compareAndSet(0, 2)) {
                        try {
                            in.close();
                        } catch (IOException ignored) {
                            // closing it is all that is wanted
                        }
                    }
                }, Math.max(0, left), TimeUnit.NANOSECONDS);
            }
            try (in) {
                data = in.readNBytes(MAX_BODY);
            } finally {
                if (watchdog != null) {
                    watchdog.cancel(false);
                }
            }
            // A body cut short reads as an end of the stream, so the state, not the bytes, says it was cut.
            if (!bodyState.compareAndSet(0, 1)) {
                throw new HttpTimeoutException("the answer's body did not come within the request timeout");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw canceled(e, method, path);
        } catch (HttpTimeoutException e) {
            throw ReduException.builder(0, ReduException.NETWORK_ERROR,
                    "No answer from redu within " + human(requestTimeout) + ".").request(method, path).cause(e).build();
        } catch (IOException e) {
            if (Thread.currentThread().isInterrupted()) {
                throw canceled(e, method, path);
            }
            if (bodyState.get() == 2) {
                throw ReduException.builder(0, ReduException.NETWORK_ERROR,
                        "No answer from redu within " + human(requestTimeout) + ".").request(method, path).cause(e)
                        .build();
            }
            throw ReduException.builder(0, ReduException.NETWORK_ERROR,
                    "The connection to redu failed before an answer came back.").request(method, path).cause(e)
                    .build();
        }
        int status = res.statusCode();
        if (status >= 400) {
            throw errorFromAnswer(status, data, res.headers(), method, path);
        }
        if (!p.rawAnswer() && !blank(data) && !Json.valid(data)) {
            throw ReduException.builder(status, ReduException.UNEXPECTED_ANSWER,
                    "redu answered HTTP " + status + " with a body that is not JSON.").request(method, path).build();
        }
        return new Answer(status, data, res.headers());
    }

    /**
     * {@link #send} with a JSON body (or none). A 429 rate_limited is sent again for up to maxRateLimitRetries
     * times: redu's rate limits answer before any route runs (the API mounts them ahead of the routes), so nothing
     * was done and the same request, with the same Idempotency-Key, is safe to send again. A 429 with any other
     * code (sandbox_busy is the sandbox service's) is not a rate limit and is returned.
     */
    Answer request(String method, String path, JsonNode body, Map<String, String> headers) {
        return send(method, path, Payload.json(body), headers);
    }

    /** {@link #request} with any payload: a JSON body, or a file's bytes. */
    Answer send(String method, String path, Payload p, Map<String, String> headers) {
        for (int attempt = 0; ; attempt++) {
            try {
                return once(method, path, p, headers);
            } catch (ReduException e) {
                if (e.status() != 429 || !e.is("rate_limited") || attempt >= maxRateLimitRetries) {
                    throw e;
                }
                Duration wait = e.retryAfter().orElse(pollInterval);
                if (wait.compareTo(MAX_RETRY_AFTER) > 0) {
                    throw e;
                }
                sleep(wait, method, path);
            }
        }
    }

    /** Waits d, or throws CANCELED when the thread is interrupted. */
    static void sleep(Duration d, String method, String path) {
        if (d.isZero() || d.isNegative()) {
            if (Thread.currentThread().isInterrupted()) {
                throw canceled(new InterruptedException(), method, path);
            }
            return;
        }
        try {
            Thread.sleep(d.toMillis(), (int) (d.toNanos() % 1_000_000));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw canceled(e, method, path);
        }
    }

    static boolean blank(byte[] b) {
        for (byte x : b) {
            if (x != ' ' && x != '\n' && x != '\r' && x != '\t') {
                return false;
            }
        }
        return true;
    }

    static String human(Duration d) {
        long ms = d.toMillis();
        if (ms % 1000 == 0) {
            return (ms / 1000) + "s";
        }
        return ms + "ms";
    }

    /** The error of a 2xx answer this client does not recognise, with redu's JSON (if any) as its details. */
    static ReduException unexpected(Answer a, String method, String path, String what) {
        ReduException.Builder b = ReduException.builder(a.status(), ReduException.UNEXPECTED_ANSWER,
                "redu answered HTTP " + a.status() + " to " + what + " with a body this client does not recognise.")
                .request(method, path);
        JsonNode n = Json.tree(a.body());
        if (n != null) {
            b.details(n);
        }
        return b.build();
    }

    /** The same without the body, for answers that may hold a terminal's password or a session's token. */
    static ReduException noSecret(Answer a, String method, String path, String what) {
        return ReduException.builder(a.status(), ReduException.UNEXPECTED_ANSWER,
                "redu answered HTTP " + a.status() + " to " + what + " with a body this client does not recognise.")
                .request(method, path).build();
    }

    /** Retry-After: seconds (redu's limiters send seconds), or an HTTP date. Null when there is none. */
    static Duration retryAfterOf(HttpHeaders h) {
        String v = h.firstValue("Retry-After").orElse("").trim();
        if (v.isEmpty()) {
            return null;
        }
        try {
            double n = Double.parseDouble(v);
            if (n >= 0 && !Double.isInfinite(n)) {
                return Duration.ofNanos((long) (n * 1e9));
            }
        } catch (NumberFormatException ignored) {
            // an HTTP date, below
        }
        try {
            ZonedDateTime at = ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME);
            Duration d = Duration.between(ZonedDateTime.now(at.getZone()), at);
            if (d.isNegative()) {
                d = Duration.ZERO;
            }
            return Duration.ofSeconds(Math.round(d.toMillis() / 1000.0));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The error of a non-2xx answer. redu's envelope is read as it is; an "error" that is a bare string gets its
     * code from the status; an answer that is not JSON (the auth layer's plain-text 403, a proxy's page) gets its
     * code from the status and a sentence of ours, with a short plain text kept as the message.
     */
    static ReduException errorFromAnswer(int status, byte[] body, HttpHeaders h, String method, String path) {
        Duration ra = retryAfterOf(h);
        ObjectNode outer = Json.object(body);
        if (outer != null && outer.has("error")) {
            JsonNode raw = outer.get("error");
            if (raw.isTextual()) {
                return ReduException.builder(status, ReduException.codeForStatus(status), raw.asText())
                        .retryAfter(ra).request(method, path).build();
            }
            if (raw.isObject()) {
                String code = Json.string(raw, "code");
                if (code == null || code.isEmpty()) {
                    code = ReduException.codeForStatus(status);
                }
                String message = Json.string(raw, "message");
                if (message == null) {
                    message = "redu answered HTTP " + status + ".";
                }
                String hint = Json.string(raw, "hint");
                JsonNode details = null;
                if (raw.has("details")) {
                    details = raw.get("details");
                } else {
                    ObjectNode rest = Json.MAPPER.createObjectNode();
                    for (Iterator<Map.Entry<String, JsonNode>> it = raw.fields(); it.hasNext();) {
                        Map.Entry<String, JsonNode> f = it.next();
                        if (!f.getKey().equals("code") && !f.getKey().equals("message") && !f.getKey().equals("hint")) {
                            rest.set(f.getKey(), f.getValue());
                        }
                    }
                    if (rest.size() > 0) {
                        details = rest;
                    }
                }
                return ReduException.builder(status, code, message).hint(hint).details(details).retryAfter(ra)
                        .request(method, path).build();
            }
        }
        String ct = h.firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
        String text = new String(body, StandardCharsets.UTF_8).trim();
        String message;
        if (!Json.valid(body) && ct.startsWith("text/plain") && body.length > 0 && body.length <= 200
                && !text.isEmpty()) {
            message = text;
        } else {
            message = "redu answered HTTP " + status
                    + " without its own error body (for example a proxy's error page).";
        }
        return ReduException.builder(status, ReduException.codeForStatus(status), message).retryAfter(ra)
                .request(method, path).build();
    }
}
