package rvn.config;

import rvn.Globals;
import java.io.IOException;
import java.io.Reader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

/**
 * Tests the legacy "config = { }" sniffing in {@link ConfigFactory}.
 *
 * @author wozza
 */
class ConfigFactoryTest {

    /** the test config uses the legacy "config = { }" wrapper */
    @Test
    void oldFormatConfigWarnsAndStripsPrefix() throws Exception {
        Path config = configResource("rvn.json");
        // instantiate first - the Rvn static block reloads the logging config
        // which clears any handlers added before this point
        ConfigFactory factory = new ConfigFactory();
        try (WarnCatcher catcher = new WarnCatcher()) {
            String content = read(factory.openConfigReader(config));
            assertTrue(content.trim().startsWith("{"), "the legacy prefix should be stripped");
            assertFalse(content.contains("config ="), "the legacy prefix should be stripped");
            // the old format warning is logged while loading the config
            factory.loadConfiguration(config);
            assertTrue(catcher.messages().contains("old config format"), "a warning should be logged");
        }
    }

    /** strict JSON is passed through untouched */
    @Test
    void strictJsonConfigIsUnchanged() throws Exception {
        Path config = Files.createTempFile("rvn", ".json");
        try {
            Files.write(config, "{\"showOutput\":true}".getBytes(StandardCharsets.UTF_8));
            ConfigFactory factory = new ConfigFactory();
            try (WarnCatcher catcher = new WarnCatcher()) {
                String content = read(factory.openConfigReader(config));
                assertEquals("{\"showOutput\":true}", content);
                assertTrue(catcher.messages().isEmpty(), "no warning for strict JSON");
            }
        } finally {
            Files.deleteIfExists(config);
        }
    }

    /** repositoryRedirects entries resolve ~ and relative local roots */
    @Test
    void repositoryRedirectsAreResolved() throws Exception {
        Path dir = Files.createTempDirectory("rvn-redirect");
        Path config = dir.resolve(".rvn.json");
        Files.write(config, ("{\"repositoryRedirects\": ["
                + "\"https://repo.maven.apache.org/maven2 -> ~/.m2/repository\","
                + "\"https://example.org/repo -> ./local-repo\","
                + "\"* -> *\""
                + "]}").getBytes(StandardCharsets.UTF_8));
        ConfigFactory factory = new ConfigFactory();
        factory.loadConfiguration(config);
        assertTrue(Globals.repositoryWildcardFallback, "'* -> *' enables the wildcard fallback");
        assertEquals(Paths.get(System.getProperty("user.home"), ".m2", "repository"),
                Globals.repositoryRedirects.get("https://repo.maven.apache.org/maven2"));
        assertEquals(dir.resolve("local-repo"),
                Globals.repositoryRedirects.get("https://example.org/repo"));
    }

    /** glob locations with wildcards in parent components walk the filesystem */
    @Test
    void globLocationWalksFileSystem() throws Exception {
        ConfigFactory factory = new ConfigFactory();
        Path base = configResource("globtest");
        // *test matches the *test-suffixed dirs, ** crosses boundaries so
        // testdir1 nested below them matches too, the trailing * takes the
        // single directory level under testdir1
        List<String> matches = factory.expandGlobLocation("*test/**/testdir1/*", base);
        Set<String> names = matches.stream()
                .map(s -> base.relativize(Paths.get(s)).toString())
                .collect(java.util.stream.Collectors.toSet());
        // NB java.nio glob semantics: ** must cross at least one directory
        // boundary, unlike ant where /a/**/b also matches /a/b - so a
        // testdir1 directly under a *test dir does NOT match, while one
        // nested below it does. The trailing * matches a single element,
        // so deeper levels below testdir1 do not match either.
        assertEquals(Set.of("alphatest/deep/mid/testdir1/sub6"), names);
    }

    /** a glob matching nothing logs a warning */
    @Test
    void globLocationNoMatchWarns() throws Exception {
        ConfigFactory factory = new ConfigFactory();
        Path base = configResource("globtest");
        try (WarnCatcher catcher = new WarnCatcher()) {
            List<String> matches = factory.expandGlobLocation("*nope*/**/nowhere", base);
            assertTrue(matches.isEmpty());
            assertTrue(catcher.messages().contains("glob location matched nothing"),
                    "a warning should be logged when a glob matches nothing");
        }
    }

    private static void deleteRecursive(Path dir) throws IOException {
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ex) {
                    // best effort
                }
            });
        }
    }

    private static Path configResource(String name) throws Exception {
        URL url = ConfigFactoryTest.class.getResource("/test/" + name);
        assertTrue(url != null, "test resource /test/" + name + " not found");
        return Paths.get(url.toURI());
    }

    private static String read(Reader reader) throws IOException {
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[1024];
        int n;
        while ((n = reader.read(buf)) != -1) {
            sb.append(buf, 0, n);
        }
        return sb.toString();
    }

    /** captures WARNING and above logged by ConfigFactory */
    private static class WarnCatcher implements AutoCloseable {

        private final Logger logger = Logger.getLogger(ConfigFactory.class.getName());
        private final StringBuilder messages = new StringBuilder();
        private final Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                    messages.append(record.getMessage()).append('\n');
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };

        WarnCatcher() {
            logger.addHandler(handler);
        }

        String messages() {
            return messages.toString();
        }

        @Override
        public void close() {
            logger.removeHandler(handler);
        }
    }
}