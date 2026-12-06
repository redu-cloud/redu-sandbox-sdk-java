package cloud.redu.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Waiting on a request that answered 202 (waitForRequest): redu holds a read of a request still running up to about
 * 10 s, so a held read is followed by the next one at once, and only a quick read waits out the rest of the poll
 * interval.
 */
class WaitSpeedTest {
    private static final String WF = "sandbox-create-1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d";

    @Test
    void aHeldReadIsFollowedAtOnceAndAQuickOneWaitsTheRestOfTheInterval() throws Exception {
        List<long[]> reads = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            long started = System.nanoTime();
            int n;
            synchronized (reads) {
                n = reads.size();
            }
            String body;
            int status;
            if (n == 0) {
                try {
                    Thread.sleep(1200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                status = 202;
                body = "{\"status\":\"pending\",\"workflow_id\":\"" + WF + "\",\"message\":\"Still running.\"}";
            } else if (n == 1) {
                status = 202;
                body = "{\"status\":\"pending\",\"workflow_id\":\"" + WF + "\",\"message\":\"Still running.\"}";
            } else {
                status = 201;
                body = "{\"id\":\"0f1e2d3c-4b5a-4968-8776-655443322110\",\"name\":null,\"template\":\"ubuntu-node\","
                        + "\"status\":\"running\",\"created_at\":\"2026-12-02T12:00:00.000Z\","
                        + "\"expires_at\":\"2026-12-02T12:15:00.000Z\"}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
            synchronized (reads) {
                reads.add(new long[] {started, System.nanoTime()});
            }
        });
        server.start();
        try {
            ReduClient client = ReduClient.builder()
                    .apiKey("key")
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                    .pollInterval(Duration.ofMillis(1000))
                    .build();
            RequestState st = client.sandboxes().waitForRequest(WF, Duration.ofSeconds(30));
            assertTrue(st.done());
            synchronized (reads) {
                assertEquals(3, reads.size());
                long afterHeldMs = (reads.get(1)[0] - reads.get(0)[1]) / 1_000_000;
                long afterQuickMs = (reads.get(2)[0] - reads.get(1)[1]) / 1_000_000;
                // the whole interval (1000 ms) before the fix; a cold JVM on a busy machine takes a little of its own
                assertTrue(afterHeldMs < 500, "after a held read the next came " + afterHeldMs + " ms later, want at once");
                assertTrue(afterQuickMs > 600, "after a quick read the next came " + afterQuickMs + " ms later, want the rest of 1000 ms");
            }
        } finally {
            server.stop(0);
        }
    }
}
