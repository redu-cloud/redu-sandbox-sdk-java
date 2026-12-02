package cloud.redu.sandbox;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * No em dash or en dash in any file of this repo (the rule of every redu repo, as redu-sandbox-sdk-go
 * no_dashes_test.go checks it).
 */
class NoDashesTest {
    /** The en dash (U+2013) and the em dash (U+2014), built from their code points so that this file holds neither. */
    static final String DASHES = new String(new int[] {0x2013, 0x2014}, 0, 2);

    static boolean hasDash(String s) {
        return s.indexOf(DASHES.charAt(0)) >= 0 || s.indexOf(DASHES.charAt(1)) >= 0;
    }

    /** Every file of the repo except git's own and the build's output. */
    static List<Path> repoFiles() throws IOException {
        List<Path> out = new ArrayList<>();
        try (Stream<Path> s = Files.walk(Paths.get("."))) {
            s.filter(Files::isRegularFile)
                    .filter(p -> !p.startsWith("./.git/") && !p.startsWith("./target/"))
                    .forEach(out::add);
        }
        return out;
    }

    @Test
    void noDashesInTheRepo() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path p : repoFiles()) {
            if (hasDash(new String(Files.readAllBytes(p), StandardCharsets.UTF_8))) {
                found.add(p.toString());
            }
        }
        if (!found.isEmpty()) {
            fail("an em dash or en dash in: " + String.join(", ", found));
        }
    }

    @Test
    void theCheckFindsADashAndTheWalkFindsTheFiles() throws IOException {
        // a known positive, so a check that matches nothing cannot pass
        assertTrue(hasDash("a " + (char) 0x2014 + " b"));
        assertTrue(hasDash(String.valueOf((char) 0x2013)));
        List<String> names = new ArrayList<>();
        for (Path p : repoFiles()) {
            names.add(p.toString().replace('\\', '/'));
        }
        for (String want : List.of("./README.md", "./pom.xml", "./.gitignore",
                "./src/main/java/cloud/redu/sandbox/Sandboxes.java", "./src/test/java/cloud/redu/sandbox/NoDashesTest.java")) {
            assertTrue(names.contains(want), "the walk missed " + want);
        }
    }
}
