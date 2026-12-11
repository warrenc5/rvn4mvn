package rvn.repo;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import rvn.Globals;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Tests settings.xml mirror ingestion into the proxy redirect state.
 *
 * @author wozza
 */
class SettingsMirrorsTest {

    @Test
    void wildcardMirrorEnablesFallback() throws Exception {
        Globals.repositoryWildcardFallback = false;
        Path settings = Files.createTempFile("settings", ".xml");
        try {
            Files.write(settings, ("<settings><mirrors>"
                    + "<mirror><id>central-mirror</id><mirrorOf>*</mirrorOf><url>http://example.org/repo/</url></mirror>"
                    + "</mirrors></settings>").getBytes());
            SettingsMirrors.ingest(settings);
            assertTrue(Globals.repositoryWildcardFallback, "mirrorOf * enables the wildcard fallback");
        } finally {
            Files.deleteIfExists(settings);
        }
    }

    @Test
    void repositoryIdMirrorDoesNotEnableFallback() throws Exception {
        Globals.repositoryWildcardFallback = false;
        Path settings = Files.createTempFile("settings", ".xml");
        try {
            Files.write(settings, ("<settings><mirrors>"
                    + "<mirror><id>central-only</id><mirrorOf>central</mirrorOf><url>http://example.org/repo/</url></mirror>"
                    + "</mirrors></settings>").getBytes());
            SettingsMirrors.ingest(settings);
            assertFalse(Globals.repositoryWildcardFallback, "mirrorOf central does not enable the wildcard fallback");
        } finally {
            Files.deleteIfExists(settings);
            Globals.repositoryWildcardFallback = false;
        }
    }
}
