package cloud.redu.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * What a published library needs, checked: the Apache-2.0 LICENSE with REDU CLOUD LTD's notice, the POM's metadata that
 * Maven Central refuses a release without, a release profile that alone signs and uploads, the README's install and
 * license lines for this version, no wording of a library that is not published yet, the secrets' wording, and no
 * production address used as an example (as redu-sandbox-sdk-go publish_test.go checks them).
 */
class PublishReadyTest {
    /**
     * The SHA-256 of the Apache License 2.0 as https://www.apache.org/licenses/LICENSE-2.0.txt has it (11358 bytes, 202
     * lines; the same file as Debian's /usr/share/common-licenses/Apache-2.0).
     */
    static final String APACHE2_SHA256 = "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30";
    static final String NOTICE = "   Copyright 2026 REDU CLOUD LTD\n";
    static final String PLACEHOLDER = "   Copyright [yyyy] [name of copyright owner]\n";

    static String read(Path p) throws Exception {
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    static String read(String path) throws Exception {
        return read(Paths.get(path));
    }

    static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    static int count(String text, String part) {
        int n = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + part.length())) {
            n++;
        }
        return n;
    }

    /** A text with its javadoc margins removed and its whitespace collapsed, lowercased. */
    static String flat(String text) {
        return text.replaceAll("\n\\s*\\*(?!/)", " ").replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    // ---- the license

    @Test
    void licenseIsTheApache2TextWithReduCloudsNotice() throws Exception {
        String text = read("LICENSE");
        assertEquals(1, count(text, NOTICE), "the notice in the appendix");
        assertFalse(text.contains("[yyyy]") || text.contains("[name of copyright owner]"), "the appendix keeps a placeholder");
        // byte for byte the standard text, but for the notice in the place the appendix gives it
        String standard = text.replace(NOTICE, PLACEHOLDER);
        assertEquals(APACHE2_SHA256, sha256(standard), "the standard Apache License 2.0 text");
        // a known negative, so a check that takes any text cannot pass
        assertNotEquals(APACHE2_SHA256, sha256(standard.replace("Version 2.0", "Version 2.1")));
    }

    @Test
    void noOtherLicenseIsNamedAnywhere() throws Exception {
        // built from parts, so that this file holds none of them
        List<String> words = List.of("propri" + "etary", "unlic" + "ensed", "licenseref-" + "propri" + "etary");
        List<String> found = new ArrayList<>();
        for (Path p : NoDashesTest.repoFiles()) {
            String low = read(p).toLowerCase(Locale.ROOT);
            for (String w : words) {
                if (low.contains(w)) {
                    found.add(p + " says " + w);
                }
            }
        }
        assertEquals(List.of(), found);
        // a known positive, so a check that matches nothing cannot pass
        assertTrue(("<license>" + "UNLIC" + "ENSED</license>").toLowerCase(Locale.ROOT).contains(words.get(1)));
    }

    // ---- the POM

    /** The POM's project element. */
    static Element pom() throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return f.newDocumentBuilder().parse(Paths.get("pom.xml").toFile()).getDocumentElement();
    }

    /** The child elements of e named name, in order. */
    static List<Element> children(Element e, String name) {
        List<Element> out = new ArrayList<>();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element && ((Element) n).getTagName().equals(name)) {
                out.add((Element) n);
            }
        }
        return out;
    }

    /** The one child element at this path of names under e. */
    static Element at(Element e, String... path) {
        Element cur = e;
        for (String name : path) {
            List<Element> c = children(cur, name);
            assertEquals(1, c.size(), "one <" + name + "> in <" + cur.getTagName() + ">");
            cur = c.get(0);
        }
        return cur;
    }

    static String text(Element e, String... path) {
        return at(e, path).getTextContent().trim();
    }

    /** The plugins of a build or pluginManagement element, by artifactId. */
    static Map<String, Element> plugins(Element parent) {
        Map<String, Element> out = new LinkedHashMap<>();
        for (Element pl : children(at(parent, "plugins"), "plugin")) {
            out.put(text(pl, "artifactId"), pl);
        }
        return out;
    }

    @Test
    void thePomCarriesWhatMavenCentralNeeds() throws Exception {
        Element p = pom();
        assertEquals("cloud.redu", text(p, "groupId"));
        assertEquals("redu-sandbox-sdk", text(p, "artifactId"));
        assertEquals("0.1.1", text(p, "version"));
        assertEquals(text(p, "version"), ReduClient.VERSION, "ReduClient.VERSION is the POM's version");
        assertEquals("jar", text(p, "packaging"));
        assertFalse(text(p, "name").isEmpty());
        String description = text(p, "description");
        assertFalse(description.isEmpty());
        assertFalse(description.toLowerCase(Locale.ROOT).contains("preview"), description);
        assertEquals("https://redu.cloud", text(p, "url"));
        Element license = at(p, "licenses", "license");
        assertEquals("Apache-2.0", text(license, "name"));
        assertEquals("https://www.apache.org/licenses/LICENSE-2.0.txt", text(license, "url"));
        Element dev = at(p, "developers", "developer");
        assertEquals("REDU CLOUD LTD", text(dev, "name"));
        assertEquals("office@redu.cloud", text(dev, "email"));
        assertEquals("https://redu.cloud", text(dev, "url"));
        assertEquals("https://redu.cloud", text(dev, "organizationUrl"));
        assertEquals("scm:git:https://github.com/redu-cloud/redu-sandbox-sdk-java.git", text(p, "scm", "connection"));
        assertEquals("scm:git:ssh://git@github.com/redu-cloud/redu-sandbox-sdk-java.git",
                text(p, "scm", "developerConnection"));
        assertEquals("https://github.com/redu-cloud/redu-sandbox-sdk-java", text(p, "scm", "url"));
    }

    @Test
    void onlyTheReleaseProfileSignsAndUploads() throws Exception {
        Element p = pom();
        Element release = null;
        for (Element profile : children(at(p, "profiles"), "profile")) {
            if (text(profile, "id").equals("release")) {
                release = profile;
            }
        }
        assertNotNull(release, "a release profile");
        Map<String, Element> released = plugins(at(release, "build"));
        assertEquals(List.of("maven-source-plugin", "maven-javadoc-plugin", "maven-gpg-plugin",
                "central-publishing-maven-plugin"), new ArrayList<>(released.keySet()));
        Element central = released.get("central-publishing-maven-plugin");
        assertEquals("org.sonatype.central", text(central, "groupId"));
        assertEquals("true", text(central, "extensions"));
        assertEquals("central", text(central, "configuration", "publishingServerId"));
        assertEquals("false", text(central, "configuration", "autoPublish"));
        // every plugin of the release is pinned, the source and javadoc ones where "mvn source:jar javadoc:jar" reads them
        Map<String, Element> managed = plugins(at(p, "build", "pluginManagement"));
        for (Map.Entry<String, Element> e : released.entrySet()) {
            Element pinned = children(e.getValue(), "version").isEmpty() ? managed.get(e.getKey()) : e.getValue();
            assertNotNull(pinned, e.getKey() + " has no version");
            assertTrue(text(pinned, "version").matches("\\d+\\.\\d+\\.\\d+"), e.getKey() + " " + text(pinned, "version"));
        }
        // a build without the profile needs no GPG key and uploads nothing
        Map<String, Element> normal = plugins(at(p, "build"));
        assertFalse(normal.containsKey("maven-gpg-plugin"), "the normal build signs");
        assertFalse(normal.containsKey("central-publishing-maven-plugin"), "the normal build uploads");
    }

    // ---- the README

    @Test
    void theReadmeInstallsThisVersionAndNamesItsLicense() throws Exception {
        String md = read("README.md");
        String v = ReduClient.VERSION;
        assertTrue(md.contains("<dependency>\n  <groupId>cloud.redu</groupId>\n  <artifactId>redu-sandbox-sdk</artifactId>\n"
                + "  <version>" + v + "</version>\n</dependency>"), "README.md has no Maven dependency for " + v);
        assertTrue(md.contains("\nimplementation(\"cloud.redu:redu-sandbox-sdk:" + v + "\")\n"),
                "README.md has no Gradle line for " + v);
        for (String want : List.of("License: Apache-2.0", "https://github.com/redu-cloud/redu-sandbox-sdk-java",
                "https://redu.cloud", "https://docs.redu.cloud/Services/sandboxes", "Copyright 2026 REDU CLOUD LTD")) {
            assertTrue(md.contains(want), "README.md does not say " + want);
        }
        assertTrue(Files.isRegularFile(Paths.get("RELEASING.md")), "RELEASING.md, which the README names");
    }

    /** README.md, docs/reference.md, the POM, RELEASING.md and the library's own sources, whose javadoc a user reads. */
    static List<Path> customerFacing() throws Exception {
        List<Path> out = new ArrayList<>(List.of(Paths.get("./README.md"), Paths.get("./docs/reference.md"), Paths.get("./pom.xml"), Paths.get("./RELEASING.md")));
        for (Path p : NoDashesTest.repoFiles()) {
            if (p.startsWith("./src/main/")) {
                out.add(p);
            }
        }
        assertTrue(out.stream().anyMatch(p -> p.endsWith("Sandboxes.java")), "the walk missed the sources: " + out);
        return out;
    }

    @Test
    void nothingReadsAsAPreviewOrALibraryNotPublishedYet() throws Exception {
        List<String> banned = List.of("preview", "not published", "unpublished", "until it is published", "not done yet");
        List<String> found = new ArrayList<>();
        for (Path p : customerFacing()) {
            String low = read(p).toLowerCase(Locale.ROOT);
            for (String w : banned) {
                if (low.contains(w)) {
                    found.add(p + " says " + w);
                }
            }
        }
        assertEquals(List.of(), found);
        // a known positive, so a check that matches nothing cannot pass
        assertTrue("Sandboxes are a Preview.".toLowerCase(Locale.ROOT).contains(banned.get(0)));
    }

    @Test
    void customerFacingTextNamesNoPartOfTheInfrastructure() throws Exception {
        // each name in two parts, so that this file holds none of them whole and a search of the repo finds none
        Pattern infra = Pattern.compile("\\b(" + String.join("|", "Open" + "Stack", "No" + "va", "Ce" + "ph", "He" + "at",
                "Oct" + "avia") + ")\\b", Pattern.CASE_INSENSITIVE);
        List<String> found = new ArrayList<>();
        for (Path p : customerFacing()) {
            if (infra.matcher(read(p)).find()) {
                found.add(p.toString());
            }
        }
        assertEquals(List.of(), found);
        assertTrue(infra.matcher("a " + "No" + "va server").find());
    }

    // ---- the secrets' wording

    /** The javadoc comment right above the declaration that starts with signature in a source file. */
    static String javadocBefore(String file, String signature) throws Exception {
        String src = read(file);
        int at = src.indexOf(signature);
        assertTrue(at >= 0, file + " has no " + signature);
        int start = src.lastIndexOf("/**", at);
        int end = src.indexOf("*/", start);
        assertTrue(start >= 0 && end < at && src.substring(end + 2, at).isBlank(), "no javadoc right above " + signature);
        return src.substring(start, end + 2);
    }

    /**
     * The API's text on where a secret's value is kept (1 Dec 2026): during the platform's maintenance a value is
     * written into the sandbox's saved state on the server it runs on, so no text may promise that redu keeps no value,
     * and each place that says where a value is says so.
     */
    @Test
    void theSecretsWordingSaysWhereAValueIsAndNeverThatNoneIsKept() throws Exception {
        String md = read("docs/reference.md");
        int start = md.indexOf("\n### Secrets\n");
        assertTrue(start >= 0, "docs/reference.md has no Secrets section");
        String section = md.substring(start + 1);
        section = section.substring(0, section.indexOf("\n### "));
        Map<String, String> texts = new LinkedHashMap<>();
        texts.put("docs/reference.md, Secrets", section);
        texts.put("SecretInput.java", read("src/main/java/cloud/redu/sandbox/SecretInput.java"));
        texts.put("CreateSandboxInput.secrets", javadocBefore("src/main/java/cloud/redu/sandbox/CreateSandboxInput.java",
                "public CreateSandboxInput secrets(SecretInput... secrets)"));
        texts.put("Sandboxes.setSecrets", javadocBefore("src/main/java/cloud/redu/sandbox/Sandboxes.java",
                "public SandboxSecrets setSecrets(String id, List<SecretInput> secrets, WaitOptions opts)"));
        List<String> promises = List.of("keeps no value", "keeps none", "never stored", "keeps no copy", "kept nowhere",
                "never written", "no value is kept");
        List<String> says = List.of("never shown back", "the sandbox's own memory", "saved state on the server it runs on",
                "readable by the platform only", "removed when the sandbox is brought back");
        List<String> wrong = new ArrayList<>();
        for (Map.Entry<String, String> e : texts.entrySet()) {
            String low = flat(e.getValue());
            for (String promise : promises) {
                if (low.contains(promise)) {
                    wrong.add(e.getKey() + " promises \"" + promise + "\"");
                }
            }
            for (String s : says) {
                if (!low.contains(s)) {
                    wrong.add(e.getKey() + " does not say \"" + s + "\"");
                }
            }
        }
        assertEquals(List.of(), wrong);
        // a known positive, so a check that matches nothing cannot pass
        assertTrue(flat("values included (redu\n     * keeps none)").contains(promises.get(1)));
    }

    // ---- example addresses

    @Test
    void noProductionAddressIsUsedAsAnExample() throws Exception {
        // the platform's own addresses are never examples (built from parts, so that this file holds none): an example
        // address is one of 203.0.113.0/24 (RFC 5737)
        String prod = "10" + ".50.";
        List<String> found = new ArrayList<>();
        for (Path p : NoDashesTest.repoFiles()) {
            if (read(p).contains(prod)) {
                found.add(p.toString());
            }
        }
        assertEquals(List.of(), found);
        // a known positive, so a check that matches nothing cannot pass
        assertTrue(("the address 10" + ".50.64.20").contains(prod));
        assertTrue(read("src/test/java/cloud/redu/sandbox/FakeRedu.java").contains("\"203.0.113.20\""),
                "the fake's example public address");
    }
}
