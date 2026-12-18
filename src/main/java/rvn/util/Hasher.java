package rvn.util;
import rvn.Globals;
import rvn.Rvn;
import rvn.config.Config;
import rvn.project.NVV;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 *
 * @author wozza
 */
public class Hasher {

    /** MessageDigest is not thread safe - one per thread */
    private final ThreadLocal<MessageDigest> md = ThreadLocal.withInitial(() -> {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    });
    private Logger log = LoggerFactory.getLogger(this.getClass());
    public Map<String, String> hashes;
    /** prefix for the per-project build hashes stored alongside the file hashes */
    static final String PROJECT_HASH_PREFIX = "project:";
    /** project combined mtime hash at the last successful build, keyed by nvv */
    private final Map<String, String> projectHashes = new ConcurrentHashMap<>();

    private static Hasher instance;

    static {
        instance = new Hasher();
    }

    public static Hasher getInstance() {
        return instance;
    }

    public Hasher() {
        hashes = new HashMap<>();
    }

    public boolean compareHashes(Path bPath, Path rPath) {

        if (bPath == null || rPath == null) {
            return false;
        }

        String bHash = this.hashes.get(bPath.toString());
        String rHash = this.hashes.get(rPath.toString());

        if (bHash == null || rHash == null) {
            log.info("no hash");
            return false;
        }
        // the fingerprint is "size:mtime" - compare the size so an installed
        // artifact matches its source regardless of mtime
        return sizeOf(bHash).equals(sizeOf(rHash));
    }

    private static String sizeOf(String fingerprint) {
        int i = fingerprint.indexOf(':');
        return i < 0 ? fingerprint : fingerprint.substring(0, i);
    }

    public boolean hashChange(Path path) {
        try {
            if (hashes.containsKey(path.toString()) && fingerprint(path).equals(hashes.get(path.toString()))) {
                log.debug("no hash change detected {}", path);
                return false;
            }
        } catch (Exception x) {
            log.warn("hash {} {}", path, x.getMessage());
        }
        return true;
    }

    public boolean update(Path path) {

        boolean updated = false;
        String newHash = null;

        if (path != null) {
            try {
                // session scoped fingerprint - never persisted
                String oldHash = hashes.put(path.toString(), newHash = fingerprint(path));
                updated = oldHash != null && !oldHash.equals(newHash);
            } catch (java.io.UncheckedIOException | java.nio.charset.MalformedInputException ex) {
                log.warn("hash {} {}", path, ex.getMessage());
            } catch (IOException ex) {
                log.warn("hash {} {}", path, ex.getMessage());
            }
        }
        return updated;

    }

    public void writeHashes() throws IOException {

        try {
            FileOutputStream fos = new FileOutputStream(Globals.hashConfig.toFile());
            ObjectOutputStream oos = new ObjectOutputStream(fos);
            // persist only the per-project build hashes - the per-file
            // fingerprint map is session scoped, not an on-disk file index
            oos.writeObject(new HashMap<>(this.projectHashes));
            fos.flush();
        } catch (IOException x) {
            log.info("write hashes " + x.getMessage());
        }
    }

    public void readHashes() throws IOException {

        if (Files.exists(Globals.hashConfig)) {
            try {
                FileInputStream fis = new FileInputStream(Globals.hashConfig.toFile());
                ObjectInputStream ois = new ObjectInputStream(fis);
                Map<String, String> persisted = (Map<String, String>) ois.readObject();
                persisted.forEach((key, value) -> {
                    // tolerate the interim prefixed format from earlier builds
                    projectHashes.put(
                            key != null && key.startsWith(PROJECT_HASH_PREFIX)
                                    ? key.substring(PROJECT_HASH_PREFIX.length())
                                    : key,
                            value);
                });
            } catch (IOException x) {
                log.warn("read hashes {}", x.getMessage());
            } catch (ClassNotFoundException x) {
                log.warn("cnf {}", x.getMessage());
            }
        } else {
            log.info("no hashes found " + Globals.hashConfig.toAbsolutePath());
        }
    }

    /**
     * Cheap per-file fingerprint: "size:mtime" - no file content is read, so
     * touch (mtime change) registers as a change.
     */
    public String fingerprint(Path value) throws IOException {
        return Files.size(value) + ":" + mtime(value);
    }

    /**
     * SHA-1 of the sorted "path:size:mtime" of every watched file under the
     * project's pom directory - null when the project has no known pom.
     * Only included files contribute: excluded directories are skipped whole
     * and entries deleted mid-walk (e.g. mvn clean removing target/)
     * are ignored rather than failing the hash.
     */
    public String projectMtimeHash(NVV nvv) {
        Path pom = Globals.buildArtifact.get(nvv);
        if (pom == null) {
            return null;
        }
        Path base = pom.getParent();
        if (base == null || !Files.isDirectory(base)) {
            return null;
        }
        List<String> entries = new ArrayList<>();
        try {
            Files.walkFileTree(base, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    // excluded directories must never contribute to the hash -
                    // skip the subtree instead of walking it and filtering
                    if (!dir.equals(base) && Config.isExcludedLocation(dir)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (watchedFile(file)) {
                        try {
                            entries.add(file + ":" + fingerprint(file));
                        } catch (IOException ex) {
                            entries.add(file + ":?");
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    // entry vanished mid-walk (e.g. mvn clean deleting
                    // target/) - ignore it, the next change re-hashes anyway
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException | java.io.UncheckedIOException ex) {
            log.warn("project hash {} {}", nvv, ex.getMessage());
            return null;
        }
        String combined = entries.stream().sorted().collect(Collectors.joining("\n"));
        MessageDigest digest = md.get();
        digest.update(combined.getBytes());
        return new String(digest.digest());
    }

    /** true when the project's combined watched file hash differs from the last successful build */
    public synchronized boolean projectHashChanged(NVV nvv) {
        String hash = projectMtimeHash(nvv);
        return hash == null || !hash.equals(projectHashes.get(nvv.toString()));
    }

    /**
     * true when a hash has been persisted for the project from a successful
     * build - false means never built here or status unknown
     */
    public boolean hasProjectHash(NVV nvv) {
        return projectHashes.containsKey(nvv.toString());
    }

    /** record the project's current combined hash as built */
    public synchronized void markProjectBuilt(NVV nvv) {
        String hash = projectMtimeHash(nvv);
        if (hash != null) {
            projectHashes.put(nvv.toString(), hash);
            try {
                writeHashes();
            } catch (IOException ex) {
                log.warn("write project hashes {}", ex.getMessage());
            }
        }
    }

    private String mtime(Path path) {
        try {
            return Long.toString(Files.getLastModifiedTime(path).toMillis());
        } catch (IOException ex) {
            return "?";
        }
    }

    private boolean watchedFile(Path path) {
        try {
            return Rvn.getPathWatcher().matchFiles(path);
        } catch (Exception ex) {
            return true;
        }
    }

}
