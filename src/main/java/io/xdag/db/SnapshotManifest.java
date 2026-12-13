/*
 * The MIT License (MIT)
 *
 * Copyright (c) 2020-2030 The XdagJ Developers
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */

package io.xdag.db;

import io.xdag.config.spec.SnapshotSpec;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * Manifest of a snapshot directory.
 *
 * <p>A snapshot is a set of RocksDB directories (blocks, addresses and contract state) plus this
 * manifest. The manifest is written last, after every directory has been copied, so a snapshot
 * without a complete manifest is a partial snapshot and must be refused instead of being booted
 * with missing state.</p>
 */
public final class SnapshotManifest {

    public static final String DIRECTORY = "SNAPSHOT";
    public static final String STAGING_DIRECTORY = "SNAPSHOT.tmp";
    public static final String FILE_NAME = "manifest.properties";
    private static final String VERSION = "1";

    private final long height;
    private final long time;
    private final boolean snapshotJ;
    private final long xrcLastAppliedHeight;

    public SnapshotManifest(long height, long time, boolean snapshotJ, long xrcLastAppliedHeight) {
        this.height = height;
        this.time = time;
        this.snapshotJ = snapshotJ;
        this.xrcLastAppliedHeight = xrcLastAppliedHeight;
    }

    public long getHeight() {
        return height;
    }

    public long getTime() {
        return time;
    }

    public boolean isSnapshotJ() {
        return snapshotJ;
    }

    public long getXrcLastAppliedHeight() {
        return xrcLastAppliedHeight;
    }

    public static Path directory(String storeDir) {
        return Paths.get(storeDir, DIRECTORY);
    }

    public static Path stagingDirectory(String storeDir) {
        return Paths.get(storeDir, STAGING_DIRECTORY);
    }

    /**
     * Loads the manifest of the snapshot directory, or returns {@code null} when no snapshot is
     * installed. A directory that exists without a complete manifest is refused.
     */
    public static SnapshotManifest load(String storeDir) {
        Path dir = directory(storeDir);
        if (!Files.isDirectory(dir)) {
            return null;
        }
        Path file = dir.resolve(FILE_NAME);
        if (!Files.isRegularFile(file)) {
            throw new IllegalStateException("snapshot directory " + dir
                    + " has no complete manifest; the snapshot is partial or was not produced by"
                    + " this version; recreate it before starting the node");
        }
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            properties.load(in);
        } catch (IOException e) {
            throw new IllegalStateException("cannot read snapshot manifest " + file, e);
        }
        if (!VERSION.equals(properties.getProperty("version"))) {
            throw new IllegalStateException("unsupported snapshot manifest version in " + file);
        }
        if (!"true".equals(properties.getProperty("complete"))) {
            throw new IllegalStateException("snapshot manifest " + file + " is marked incomplete");
        }
        try {
            return new SnapshotManifest(
                    Long.parseLong(properties.getProperty("height")),
                    Long.parseLong(properties.getProperty("time")),
                    Boolean.parseBoolean(properties.getProperty("snapshotJ")),
                    Long.parseLong(properties.getProperty("xrcLastAppliedHeight")));
        } catch (RuntimeException e) {
            throw new IllegalStateException("malformed snapshot manifest " + file, e);
        }
    }

    /**
     * Refuses a snapshot whose height does not match the configured snapshot height. Running with
     * a stale snapshot would silently start the node on a different chain state than requested.
     */
    public void requireMatches(SnapshotSpec spec) {
        if (spec == null || !spec.isSnapshotEnabled() || spec.getSnapshotHeight() <= 0) {
            throw new IllegalStateException("a snapshot is installed at height " + height
                    + " but snapshots are not enabled in the configuration");
        }
        if (spec.getSnapshotHeight() != height) {
            throw new IllegalStateException("snapshot height mismatch: the installed snapshot is at"
                    + " height " + height + " but the configuration requests "
                    + spec.getSnapshotHeight() + "; refusing to start on stale state");
        }
    }

    /** Writes the manifest into {@code snapshotDir}; called only after all data was copied. */
    public void write(Path snapshotDir) throws IOException {
        Properties properties = new Properties();
        properties.setProperty("version", VERSION);
        properties.setProperty("height", Long.toString(height));
        properties.setProperty("time", Long.toString(time));
        properties.setProperty("snapshotJ", Boolean.toString(snapshotJ));
        properties.setProperty("xrcLastAppliedHeight", Long.toString(xrcLastAppliedHeight));
        properties.setProperty("complete", "true");
        Path file = snapshotDir.resolve(FILE_NAME);
        try (OutputStream out = Files.newOutputStream(file)) {
            properties.store(out, "XDAGJ snapshot manifest");
        }
    }

    /**
     * Copies the contract database of an installed snapshot over the live database. Used on the
     * first boot after a snapshot was installed, before the contract engine opens the database.
     */
    public static void installContractDatabase(String storeDir) {
        Path staged = directory(storeDir).resolve("CONTRACT");
        if (!Files.isDirectory(staged)) {
            throw new IllegalStateException("snapshot at " + directory(storeDir)
                    + " does not contain the CONTRACT database; refusing to start with an empty"
                    + " contract state");
        }
        Path live = Paths.get(storeDir, "CONTRACT");
        try {
            deleteRecursively(live);
            copyRecursively(staged, live);
        } catch (IOException e) {
            throw new IllegalStateException("failed to install the CONTRACT database from the snapshot", e);
        }
    }

    /**
     * Atomically replaces {@code SNAPSHOT} with a fully built staging directory. The old snapshot
     * is kept as {@code SNAPSHOT.old} until the new one is in place.
     */
    public static void commitStaging(String storeDir, SnapshotManifest manifest) throws IOException {
        Path staging = stagingDirectory(storeDir);
        Path target = directory(storeDir);
        Path previous = Paths.get(storeDir, DIRECTORY + ".old");
        Files.createDirectories(staging);
        manifest.write(staging);
        deleteRecursively(previous);
        if (Files.exists(target)) {
            Files.move(target, previous, StandardCopyOption.REPLACE_EXISTING);
        }
        try {
            Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(staging, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static void deleteRecursively(Path path) throws IOException {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(path)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    throw new IllegalStateException("cannot delete " + p, e);
                }
            });
        }
    }

    public static void copyRecursively(Path source, Path target) throws IOException {
        if (!Files.isDirectory(source)) {
            return;
        }
        Files.createDirectories(target);
        try (Stream<Path> walk = Files.walk(source)) {
            for (Path path : walk.toList()) {
                Path destination = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else {
                    Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }
}
