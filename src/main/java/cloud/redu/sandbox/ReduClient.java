package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A client for the redu.cloud API. It is safe for concurrent use. Make one with {@link #builder()}:
 *
 * <pre>{@code
 * ReduClient client = ReduClient.builder().apiKey(System.getenv("REDU_API_KEY")).build();
 * Sandbox sb = client.sandboxes().create(CreateSandboxInput.of("ubuntu-node"));
 * }</pre>
 *
 * <p>Every call blocks the calling thread until it ends. Interrupting that thread ends the call with
 * {@link ReduException#CANCELED} (and keeps the thread's interrupt flag set).
 */
public final class ReduClient {
    /** This client's version, sent in its User-Agent. */
    public static final String VERSION = "0.1.1";
    /** Where the API is when neither {@link Builder#baseUrl} nor REDU_API_BASE says otherwise. */
    public static final String DEFAULT_BASE_URL = "https://console.redu.cloud";
    /** One HTTP request. redu holds a sandbox request up to about 40 s before it answers 202; this leaves room. */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(120);
    /** Between reads of a request that answered 202. */
    public static final Duration DEFAULT_POLL_INTERVAL = Duration.ofSeconds(5);
    /** How many times a 429 rate_limited is sent again after its Retry-After. */
    public static final int DEFAULT_MAX_RATE_LIMIT_RETRIES = 2;

    private final Transport transport;
    private final Sandboxes sandboxes;

    private ReduClient(Transport transport) {
        this.transport = transport;
        this.sandboxes = new Sandboxes(transport);
    }

    /** A builder. */
    public static Builder builder() {
        return new Builder();
    }

    /** Every /v1/sandboxes route. */
    public Sandboxes sandboxes() {
        return sandboxes;
    }

    /** The base URL this client calls, without a trailing slash. */
    public String baseUrl() {
        return transport.baseUrl;
    }

    /**
     * Reads GET /v1/capabilities: what the API offers this caller (its scopes, and which features are on for it).
     */
    public JsonNode capabilities() {
        String path = "/v1/capabilities";
        Transport.Answer a = transport.request("GET", path, null, null);
        if (a.body().length == 0) {
            return Json.MAPPER.createObjectNode();
        }
        JsonNode n = Json.tree(a.body());
        if (n == null || !n.isObject()) {
            throw Transport.unexpected(a, "GET", path, "the capabilities");
        }
        return n;
    }

    /**
     * Whether sandboxes are on for this caller, from the sandboxes block of GET /v1/capabilities. For an API key it
     * says whether sandboxes are available for the key's account; the key still needs a sandbox scope.
     */
    public boolean sandboxesEnabled() {
        JsonNode s = capabilities().get("sandboxes");
        return s != null && s.isObject() && s.path("enabled").isBoolean() && s.get("enabled").asBoolean();
    }

    /** Builds a {@link ReduClient}. */
    public static final class Builder {
        private String apiKey;
        private Supplier<String> tokenSource;
        private String baseUrl;
        private HttpClient httpClient;
        private Duration requestTimeout = DEFAULT_REQUEST_TIMEOUT;
        private Duration pollInterval = DEFAULT_POLL_INTERVAL;
        private int maxRateLimitRetries = DEFAULT_MAX_RATE_LIMIT_RETRIES;
        private String userAgent;
        private Function<String, String> env = System::getenv;

        private Builder() {
        }

        /**
         * The API key, sent as "Authorization: Bearer &lt;key&gt;". A key reaches sandboxes only when it was granted
         * sandbox:* or the route's own sandbox:&lt;action&gt;: a full-access "*" key does not include them (403
         * insufficient_scope). Without an API key or a token, the client reads REDU_API_KEY.
         */
        public Builder apiKey(String key) {
            if (key == null || key.isEmpty()) {
                throw new IllegalArgumentException("redu: apiKey needs a non-empty key");
            }
            this.apiKey = key;
            return this;
        }

        /** A signed-in session's access token, sent as "Authorization: Bearer &lt;token&gt;". */
        public Builder token(String token) {
            if (token == null || token.isEmpty()) {
                throw new IllegalArgumentException("redu: token needs a non-empty token");
            }
            this.tokenSource = () -> token;
            return this;
        }

        /** A function that hands a fresh session token to each request (a session's access token expires). */
        public Builder tokenSource(Supplier<String> source) {
            this.tokenSource = Objects.requireNonNull(source, "redu: tokenSource needs a function");
            return this;
        }

        /** Where the API is. Default: REDU_API_BASE from the environment, else {@link #DEFAULT_BASE_URL}. */
        public Builder baseUrl(String url) {
            this.baseUrl = url;
            return this;
        }

        /**
         * The HttpClient to send requests with. Default: a new HTTP/1.1 client. Each request is bounded by
         * {@link #requestTimeout}.
         */
        public Builder httpClient(HttpClient client) {
            this.httpClient = Objects.requireNonNull(client, "redu: httpClient needs a client");
            return this;
        }

        /** How long one HTTP request may take before it is cut. Default 120 s; zero means no limit. */
        public Builder requestTimeout(Duration d) {
            if (d == null || d.isNegative()) {
                throw new IllegalArgumentException("redu: the request timeout cannot be negative");
            }
            this.requestTimeout = d;
            return this;
        }

        /** How often a request that answered 202 is read again. Default 5 s. */
        public Builder pollInterval(Duration d) {
            if (d == null || d.isNegative()) {
                throw new IllegalArgumentException("redu: the poll interval cannot be negative");
            }
            this.pollInterval = d;
            return this;
        }

        /**
         * How many times a request refused by redu's rate limits (429 rate_limited) is sent again after its
         * Retry-After. Safe for every route: the limits answer before any route runs. Default 2.
         */
        public Builder maxRateLimitRetries(int n) {
            if (n < 0) {
                throw new IllegalArgumentException("redu: the rate limit retries cannot be negative");
            }
            this.maxRateLimitRetries = n;
            return this;
        }

        /** The User-Agent. Default "redu-sandbox-sdk-java/&lt;VERSION&gt;". */
        public Builder userAgent(String ua) {
            this.userAgent = ua;
            return this;
        }

        /** Where REDU_API_KEY and REDU_API_BASE are read from. Tests only. */
        Builder env(Function<String, String> env) {
            this.env = Objects.requireNonNull(env);
            return this;
        }

        /**
         * The client. It needs a credential: {@link #apiKey}, {@link #token} or {@link #tokenSource}, else the
         * REDU_API_KEY environment variable. Give an API key or a token, not both.
         *
         * @throws IllegalStateException when the credential or the base URL is missing or wrong
         */
        public ReduClient build() {
            if (apiKey != null && tokenSource != null) {
                throw new IllegalStateException("redu: give an API key or a token, not both");
            }
            String key = apiKey;
            if (key == null && tokenSource == null) {
                String k = env.apply("REDU_API_KEY");
                if (k == null || k.isEmpty()) {
                    throw new IllegalStateException(
                            "redu: no credential: use apiKey or token, or set REDU_API_KEY");
                }
                key = k;
            }
            String base = baseUrl;
            if (base == null || base.isEmpty()) {
                base = env.apply("REDU_API_BASE");
            }
            if (base == null || base.isEmpty()) {
                base = DEFAULT_BASE_URL;
            }
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            if (!base.startsWith("http://") && !base.startsWith("https://")) {
                throw new IllegalStateException(
                        "redu: the base URL must start with http:// or https://, got \"" + base + "\"");
            }
            HttpClient http = httpClient;
            if (http == null) {
                // HTTP/1.1: no h2c upgrade on a plain http:// base. Java's client re-sends by itself only a GET or a
                // HEAD whose kept-alive connection broke, never a POST or a DELETE, so a keyed create is never
                // replayed behind the caller's back.
                http = HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofSeconds(30))
                        .build();
            }
            String ua = userAgent == null || userAgent.isEmpty() ? "redu-sandbox-sdk-java/" + VERSION : userAgent;
            Transport t = new Transport(key, tokenSource, base, http, requestTimeout, pollInterval,
                    maxRateLimitRetries, ua);
            return new ReduClient(t);
        }
    }
}
