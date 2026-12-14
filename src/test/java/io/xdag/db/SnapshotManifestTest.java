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

import io.xdag.Network;
import io.xdag.config.DevnetConfig;
import io.xdag.config.spec.SnapshotSpec;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class SnapshotManifestTest {

    @Rule
    public TemporaryFolder root = new TemporaryFolder();

    private SnapshotSpec spec(long height) {
        DevnetConfig config = new DevnetConfig();
        config.getSnapshotSpec().snapshotEnable();
        config.getSnapshotSpec().setSnapshotHeight(height);
        config.getSnapshotSpec().setSnapshotTime(1234567L);
        return config.getSnapshotSpec();
    }


    @Test
    public void testExtendedManifestRoundTrip() throws Exception {
        Path dir = SnapshotManifest.directory(root.getRoot().getAbsolutePath());
        Files.createDirectories(dir);
        String digest = "ab".repeat(32);
        new SnapshotManifest(1000, 5000, true, 1000, "devnet", 22598, digest).write(dir);

        SnapshotManifest loaded = SnapshotManifest.load(root.getRoot().getAbsolutePath());
        assertEquals("devnet", loaded.getNetwork());
        assertEquals(22598, loaded.getChainId());
        assertEquals(digest, loaded.getStateDigest());
    }

    @Test
    public void testNetworkAndChainIdMismatchAreRefused() {
        String digest = "00".repeat(32);
        SnapshotManifest manifest = new SnapshotManifest(1000, 5000, true, 1000,
                "mainnet", 22596, digest);
        manifest.requireMatches(spec(1000), Network.MAINNET, 22596);
        try {
            manifest.requireMatches(spec(1000), Network.TESTNET, 22597);
            fail("a snapshot from another network must be refused");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("network mismatch"));
        }
        try {
            manifest.requireMatches(spec(1000), Network.MAINNET, 22597);
            fail("a snapshot from another chain id must be refused");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("chain id mismatch"));
        }
    }

    @Test
    public void testMalformedStateDigestIsRefused() throws Exception {
        Path dir = SnapshotManifest.directory(root.getRoot().getAbsolutePath());
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(SnapshotManifest.FILE_NAME),
                "version=1\nheight=10\ntime=20\nsnapshotJ=true\nxrcLastAppliedHeight=10\n"
                        + "stateDigest=not-a-digest\ncomplete=true\n", StandardCharsets.UTF_8);
        try {
            SnapshotManifest.load(root.getRoot().getAbsolutePath());
            fail("a manifest with an invalid state digest must be refused");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("malformed"));
        }
    }

    @Test
    public void testRoundTrip() throws Exception {
        Path dir = SnapshotManifest.directory(root.getRoot().getAbsolutePath());
        Files.createDirectories(dir);
        new SnapshotManifest(1000, 5000, true, 1000).write(dir);

        SnapshotManifest loaded = SnapshotManifest.load(root.getRoot().getAbsolutePath());
        assertEquals(1000, loaded.getHeight());
        assertEquals(5000, loaded.getTime());
        assertTrue(loaded.isSnapshotJ());
        assertEquals(1000, loaded.getXrcLastAppliedHeight());
    }

    @Test
    public void testMissingManifestIsNotASnapshot() {
        assertNull(SnapshotManifest.load(root.getRoot().getAbsolutePath()));
    }

    @Test
    public void testDirectoryWithoutManifestIsRefused() throws Exception {
        Files.createDirectories(SnapshotManifest.directory(root.getRoot().getAbsolutePath()));
        try {
            SnapshotManifest.load(root.getRoot().getAbsolutePath());
            fail("a snapshot directory without a manifest is partial and must be refused");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("partial"));
        }
    }

    @Test
    public void testIncompleteManifestIsRefused() throws Exception {
        Path dir = SnapshotManifest.directory(root.getRoot().getAbsolutePath());
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(SnapshotManifest.FILE_NAME),
                "version=1\nheight=10\ntime=20\nsnapshotJ=true\nxrcLastAppliedHeight=10\n"
                        + "complete=false\n", StandardCharsets.UTF_8);
        try {
            SnapshotManifest.load(root.getRoot().getAbsolutePath());
            fail("an incomplete manifest must be refused");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("incomplete"));
        }
    }

    @Test
    public void testStaleSnapshotHeightIsRefused() {
        SnapshotManifest manifest = new SnapshotManifest(1000, 5000, true, 1000);
        // Matching configuration is accepted.
        manifest.requireMatches(spec(1000));
        try {
            manifest.requireMatches(spec(900));
            fail("a snapshot from a different height must be refused");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("height mismatch"));
        }
    }

    @Test
    public void testSnapshotWithDisabledSnapshotConfigIsRefused() {
        DevnetConfig config = new DevnetConfig();
        try {
            new SnapshotManifest(1000, 5000, true, 1000).requireMatches(config.getSnapshotSpec());
            fail("an installed snapshot must not be ignored by a configuration without snapshots");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("not enabled"));
        }
    }

    @Test
    public void testCommitStagingReplacesPreviousSnapshotAtomically() throws Exception {
        Path store = root.getRoot().toPath();
        Path old = SnapshotManifest.directory(store.toString());
        Files.createDirectories(old.resolve("BLOCKS"));
        Files.writeString(old.resolve("BLOCKS").resolve("marker"), "old");

        Path staging = SnapshotManifest.stagingDirectory(store.toString());
        Files.createDirectories(staging.resolve("BLOCKS"));
        Files.writeString(staging.resolve("BLOCKS").resolve("marker"), "new");
        Files.createDirectories(staging.resolve("CONTRACT"));
        Files.writeString(staging.resolve("CONTRACT").resolve("marker"), "contract");

        SnapshotManifest.commitStaging(store.toString(),
                new SnapshotManifest(2000, 6000, true, 2000));

        assertEquals("new", Files.readString(old.resolve("BLOCKS").resolve("marker")));
        assertEquals("contract", Files.readString(old.resolve("CONTRACT").resolve("marker")));
        assertFalse(Files.exists(staging));
        assertEquals(2000, SnapshotManifest.load(store.toString()).getHeight());
    }

    @Test
    public void testInstallContractDatabaseReplacesLiveState() throws Exception {
        Path store = root.getRoot().toPath();
        Path snapshot = SnapshotManifest.directory(store.toString());
        Files.createDirectories(snapshot.resolve("CONTRACT"));
        Files.writeString(snapshot.resolve("CONTRACT").resolve("marker"), "snapshot");
        Path live = store.resolve("CONTRACT");
        Files.createDirectories(live);
        Files.writeString(live.resolve("stale"), "stale");

        SnapshotManifest.installContractDatabase(store.toString());

        assertEquals("snapshot",
                Files.readString(store.resolve("CONTRACT").resolve("marker")));
        assertFalse(Files.exists(store.resolve("CONTRACT").resolve("stale")));
    }

    @Test
    public void testInstallRefusesSnapshotWithoutContractDatabase() throws Exception {
        Path store = root.getRoot().toPath();
        Files.createDirectories(SnapshotManifest.directory(store.toString()));
        try {
            SnapshotManifest.installContractDatabase(store.toString());
            fail("a snapshot without CONTRACT must not be booted");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("CONTRACT"));
        }
    }

    @Test
    public void testCopyRecursivelyCopiesNestedFiles() throws Exception {
        Path source = root.newFolder().toPath().resolve("source");
        Files.createDirectories(source.resolve("a/b"));
        Files.writeString(source.resolve("a/b/file"), "data");
        Path target = root.newFolder().toPath().resolve("target");
        SnapshotManifest.copyRecursively(source, target);
        assertArrayEquals("data".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(target.resolve("a/b/file")));
    }
}
