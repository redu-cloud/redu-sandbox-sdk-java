package cloud.redu.sandbox;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.function.Executable;

/** What every test file shares: a client of the fake that polls fast. */
final class Support {
    private Support() {
    }

    static ReduClient.Builder builder(FakeRedu fake) {
        return ReduClient.builder()
                .baseUrl(fake.url())
                .pollInterval(Duration.ofMillis(5))
                .requestTimeout(Duration.ofSeconds(10))
                .env(k -> null);
    }

    static ReduClient client(FakeRedu fake) {
        return builder(fake).apiKey(FakeRedu.KEY_OK).build();
    }

    static ReduClient client(FakeRedu fake, String key) {
        return builder(fake).apiKey(key).build();
    }

    static ReduException fails(Executable e) {
        return assertThrows(ReduException.class, e);
    }

    static FakeRedu.Resp envelope(int status, String code, String message) {
        return FakeRedu.Resp.json(status, Map.of("error", Map.of("code", code, "message", message)));
    }

    static FakeRedu.Resp proxyPage(int status) {
        return FakeRedu.Resp.text(status, "text/html", "<html><body>" + status + " Bad Gateway</body></html>");
    }
}
