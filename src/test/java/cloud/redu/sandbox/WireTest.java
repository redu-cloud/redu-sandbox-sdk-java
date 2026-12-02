package cloud.redu.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Raw HTTP/1.1 on a socket, for what the fake cannot do: an answer whose body stalls after its headers, and a
 * kept-alive connection that breaks after redu took a request.
 */
class WireTest {

    /** A server with one behaviour per connection, by the connection's number (1 first). */
    static final class Wire implements AutoCloseable {
        interface Handler {
            void serve(int connection, Socket s, InputStream in, OutputStream out) throws IOException;
        }

        final ServerSocket server;
        final List<String> requests = new CopyOnWriteArrayList<>();
        final AtomicInteger connections = new AtomicInteger();
        final List<Socket> open = new CopyOnWriteArrayList<>();

        Wire(Handler h) throws IOException {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread t = new Thread(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket s = server.accept();
                        open.add(s);
                        int n = connections.incrementAndGet();
                        Thread c = new Thread(() -> {
                            try {
                                h.serve(n, s, s.getInputStream(), s.getOutputStream());
                            } catch (IOException e) {
                                // the client went away
                            }
                        });
                        c.setDaemon(true);
                        c.start();
                    } catch (IOException e) {
                        return;
                    }
                }
            });
            t.setDaemon(true);
            t.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getLocalPort();
        }

        /** Reads one request (headers and a Content-Length body); its request line, or null at the end. */
        String read(InputStream in) throws IOException {
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int c;
            while ((c = in.read()) >= 0) {
                head.write(c);
                byte[] b = head.toByteArray();
                int n = b.length;
                if (n >= 4 && b[n - 4] == '\r' && b[n - 3] == '\n' && b[n - 2] == '\r' && b[n - 1] == '\n') {
                    break;
                }
            }
            if (c < 0) {
                return null;
            }
            String h = head.toString(StandardCharsets.ISO_8859_1);
            int len = 0;
            for (String line : h.split("\r\n")) {
                if (line.toLowerCase().startsWith("content-length:")) {
                    len = Integer.parseInt(line.substring(15).trim());
                }
            }
            in.readNBytes(len);
            String line = h.split("\r\n")[0];
            requests.add(line);
            return line;
        }

        static void answer(OutputStream out, int status, String json) throws IOException {
            byte[] b = json.getBytes(StandardCharsets.UTF_8);
            out.write(("HTTP/1.1 " + status + " X\r\nContent-Type: application/json\r\nContent-Length: " + b.length
                    + "\r\nConnection: keep-alive\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            out.write(b);
            out.flush();
        }

        long count(String prefix) {
            return requests.stream().filter(r -> r.startsWith(prefix)).count();
        }

        @Override
        public void close() throws IOException {
            server.close();
            for (Socket s : open) {
                s.close();
            }
        }
    }

    static ReduClient client(String url, Duration requestTimeout) {
        return ReduClient.builder().apiKey("k").baseUrl(url).pollInterval(Duration.ofMillis(5))
                .requestTimeout(requestTimeout).env(k -> null).build();
    }

    @Test
    void anAnswerWhoseBodyStallsIsCutAtTheRequestTimeout() throws Exception {
        // Headers at once, then part of the body, then nothing: the request timeout must still end each request, and
        // the read is tried three times in all, as a read with no answer is.
        Wire[] self = new Wire[1];
        try (Wire w = new Wire((n, s, in, out) -> {
            while (self[0].read(in) != null) {
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 100\r\n\r\n"
                        + "{\"sandboxes\":").getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        })) {
            self[0] = w;
            ReduClient c = client(w.url(), Duration.ofMillis(500));
            ReduException e = assertTimeoutPreemptively(Duration.ofSeconds(20),
                    () -> assertThrows(ReduException.class, () -> c.sandboxes().list()));
            assertEquals(ReduException.NETWORK_ERROR, e.code());
            assertEquals("No answer from redu within 500ms.", e.reduMessage());
            assertEquals(3, w.count("GET /v1/sandboxes "));
        }
    }

    @Test
    void aCreateWhoseAnswerIsLostOnAReusedConnectionIsSentOnce() throws Exception {
        Wire[] self = new Wire[1];
        try (Wire w = new Wire((n, s, in, out) -> {
            int onThis = 0;
            String line;
            while ((line = self[0].read(in)) != null) {
                onThis++;
                if (n == 1 && onThis == 2) {
                    // Taken, never answered: the kept-alive connection breaks.
                    s.close();
                    return;
                }
                if (line.startsWith("POST /v1/sandboxes ")) {
                    Wire.answer(out, 201, "{\"id\":\"sb-1\",\"template\":\"base\",\"status\":\"running\"}");
                } else {
                    Wire.answer(out, 200, "{\"sandboxes\":[]}");
                }
            }
        })) {
            self[0] = w;
            ReduClient c = client(w.url(), Duration.ofSeconds(10));
            c.sandboxes().list();
            ReduException e = assertThrows(ReduException.class,
                    () -> c.sandboxes().create(CreateSandboxInput.of("base")));
            assertEquals(ReduException.NETWORK_ERROR, e.code());
            assertEquals(1, w.count("POST /v1/sandboxes "));
        }
    }

    @Test
    void aTakeOrAForkWhoseAnswerIsLostOnAReusedConnectionIsSentOnce() throws Exception {
        // A take and a fork make something each time redu gets them, as a create does. A take without a name and a
        // fork with every default are sent with no body: .NET's SocketsHttpHandler sends such a POST again by itself
        // when its kept-alive connection closes before any answer (redu-sandbox-sdk-dotnet ReplayTests, 20 Nov 2026).
        // Java's client sends a request again only for GET and HEAD, so here each one, with no body or with a body and
        // a key, reaches redu once. A copy sent again would reach a new connection, which answers 200 to anything: it
        // would show in the count, and as unexpected_answer instead of network_error.
        String id = "11111111-2222-4333-8444-555555555555";
        for (String what : List.of("take", "fork")) {
            for (boolean withBodyAndKey : List.of(false, true)) {
                Wire[] self = new Wire[1];
                try (Wire w = new Wire((n, s, in, out) -> {
                    int onThis = 0;
                    while (self[0].read(in) != null) {
                        onThis++;
                        if (n == 1 && onThis == 2) {
                            // Taken, never answered: the kept-alive connection breaks.
                            s.close();
                            return;
                        }
                        Wire.answer(out, 200, "{\"sandboxes\":[]}");
                    }
                })) {
                    self[0] = w;
                    ReduClient c = client(w.url(), Duration.ofSeconds(10));
                    c.sandboxes().list();
                    CreateOptions keyed = withBodyAndKey ? new CreateOptions().idempotencyKey("k-2") : null;
                    ReduException e = assertThrows(ReduException.class, () -> {
                        if (what.equals("take")) {
                            c.sandboxes().takeSnapshot(id, withBodyAndKey ? "before" : null, keyed);
                        } else {
                            c.sandboxes().fork(id, withBodyAndKey ? new ForkInput().name("copy") : null, keyed);
                        }
                    });
                    String label = what + (withBodyAndKey ? " with a body and a key" : " with no body");
                    String route = "POST /v1/sandboxes/" + id + (what.equals("take") ? "/snapshots " : "/fork ");
                    assertEquals(1, w.count(route), label);
                    assertEquals(ReduException.NETWORK_ERROR, e.code(), label);
                }
            }
        }
    }
}
