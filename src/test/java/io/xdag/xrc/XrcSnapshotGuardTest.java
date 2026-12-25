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

package io.xdag.xrc;

import io.xdag.Kernel;
import io.xdag.Wallet;
import io.xdag.config.DevnetConfig;
import io.xdag.core.Block;
import io.xdag.core.BlockInfo;
import io.xdag.core.BlockchainImpl;
import io.xdag.crypto.SampleKeys;
import io.xdag.crypto.keys.ECKeyPair;
import io.xdag.db.AddressStore;
import io.xdag.db.SnapshotManifest;
import io.xdag.db.rocksdb.AddressStoreImpl;
import io.xdag.db.rocksdb.BlockStoreImpl;
import io.xdag.db.rocksdb.DatabaseFactory;
import io.xdag.db.rocksdb.DatabaseName;
import io.xdag.db.rocksdb.OrphanBlockStoreImpl;
import io.xdag.db.rocksdb.RocksdbFactory;
import io.xdag.db.rocksdb.RocksdbKVSource;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.Mockito;
import org.apache.tuweni.bytes.Bytes32;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Snapshot guard tests: a node must install the CONTRACT database of a matching snapshot and must
 * refuse a snapshot whose contract state is stale or missing.
 */
public class XrcSnapshotGuardTest {

    private static final long SNAPSHOT_HEIGHT = 5;

    @Rule
    public TemporaryFolder root = new TemporaryFolder();

    private final ECKeyPair key = ECKeyPair.fromPrivateKey(SampleKeys.SRIVATE_KEY);

    private DevnetConfig config;
    private Path dir;
    private DatabaseFactory dbFactory;

    private void prepareConfig(boolean snapshotEnabled, long snapshotHeight) {
        config = new DevnetConfig();
        dir = root.getRoot().toPath();
        config.getNodeSpec().setStoreDir(dir.toString());
        config.getNodeSpec().setStoreBackupDir(dir.toString());
        config.setWalletFilePath(dir.resolve("wallet.dat").toString());
        config.setXrcEnabled(true);
        config.setXrcActivationHeight(0);
        config.setXrcChainId(0x5846);
        if (snapshotEnabled) {
            config.getSnapshotSpec().snapshotEnable();
            config.getSnapshotSpec().setSnapshotJ(true);
            config.getSnapshotSpec().setSnapshotHeight(snapshotHeight);
            config.getSnapshotSpec().setSnapshotTime(1234567L);
        }
    }

    private Kernel kernelWithStores() {
        Wallet wallet = new Wallet(config);
        wallet.unlock("password");
        wallet.setAccounts(List.of(key));
        wallet.flush();

        Kernel kernel = new Kernel(config, key);
        kernel.setWallet(wallet);
        dbFactory = new RocksdbFactory(config);
        kernel.setDbFactory(dbFactory);

        BlockStoreImpl blockStore = new BlockStoreImpl(
                dbFactory.getDB(DatabaseName.INDEX),
                dbFactory.getDB(DatabaseName.TIME),
                dbFactory.getDB(DatabaseName.BLOCK),
                dbFactory.getDB(DatabaseName.TXHISTORY));
        blockStore.start();
        kernel.setBlockStore(blockStore);

        OrphanBlockStoreImpl orphan = new OrphanBlockStoreImpl(dbFactory.getDB(DatabaseName.ORPHANIND), kernel);
        orphan.start();
        kernel.setOrphanBlockStore(orphan);

        AddressStoreImpl addressStore = new AddressStoreImpl(dbFactory.getDB(DatabaseName.ADDRESS));
        addressStore.start();
        kernel.setAddressStore(addressStore);
        kernel.setTxHistoryStore(Mockito.mock(io.xdag.db.TransactionHistoryStore.class));
        return kernel;
    }

    private void closeStores() {
        if (dbFactory != null) {
            dbFactory.close();
            dbFactory = null;
        }
    }

    @After
    public void tearDown() {
        closeStores();
    }

    private void writeSnapshotContract(long lastAppliedHeight) throws Exception {
        writeSnapshotContract(lastAppliedHeight, null, null, null, 0);
    }

    private void writeSnapshotContract(long lastAppliedHeight, String dbDigest,
                                       String manifestDigest, String network, int chainId)
            throws Exception {
        Path snapshotDir = SnapshotManifest.directory(dir.toString());
        Files.createDirectories(snapshotDir);
        Path contractDir = snapshotDir.resolve("CONTRACT");
        Files.createDirectories(contractDir);

        RocksdbKVSource source = new RocksdbKVSource("SNAPSHOT/CONTRACT");
        source.setConfig(config);
        source.init();
        try {
            XrcContractStore store = new XrcContractStore(source);
            store.putMeta(XrcContractStore.META_LAST_HEIGHT,
                    XrcGasMarket.longToBytes(lastAppliedHeight));
            if (dbDigest != null) {
                store.putMeta(XrcContractStore.META_STATE_DIGEST,
                        org.bouncycastle.util.encoders.Hex.decode(dbDigest));
            }
            XrcGasMarket market = new XrcGasMarket(store, 0);
            for (long height = 1; height <= lastAppliedHeight; height++) {
                market.beginBlock(height);
                market.commitBlock(new XrcBlockContext(height, market.baseFeeAt(height),
                        XrcConstants.BLOCK_GAS_LIMIT, null));
                store.put(XrcContractStore.metaKey(
                                ("gasDigest/" + height).getBytes(StandardCharsets.UTF_8)),
                        new byte[32]);
            }
        } finally {
            source.close();
        }
        new SnapshotManifest(SNAPSHOT_HEIGHT, 1234567L, true, lastAppliedHeight,
                network, chainId, manifestDigest).write(snapshotDir);
    }

    @Test
    public void testMatchingSnapshotIsInstalledBeforeTheEngineStarts() throws Exception {
        prepareConfig(true, SNAPSHOT_HEIGHT);
        writeSnapshotContract(SNAPSHOT_HEIGHT);
        Kernel kernel = kernelWithStores();

        XrcEngine engine = XrcEngine.create(kernel);
        assertEquals(SNAPSHOT_HEIGHT, engine.getLastAppliedHeight());
        assertTrue("the snapshot CONTRACT database must be copied into the live database",
                Files.isDirectory(dir.resolve("CONTRACT")));
    }

    @Test
    public void testSnapshotContractDigestMismatchIsRefused() throws Exception {
        prepareConfig(true, SNAPSHOT_HEIGHT);
        writeSnapshotContract(SNAPSHOT_HEIGHT, "11".repeat(32), "22".repeat(32), "devnet",
                0x5846);
        Kernel kernel = kernelWithStores();

        try {
            XrcEngine.create(kernel);
            fail("a snapshot whose CONTRACT digest does not match its manifest must be refused");
        } catch (IllegalStateException expected) {
            Throwable cause = expected.getCause() == null ? expected : expected.getCause();
            assertTrue(cause.getMessage(), cause.getMessage().contains("digest mismatch"));
        }
    }

    @Test
    public void testSnapshotNetworkMismatchIsRefused() throws Exception {
        prepareConfig(true, SNAPSHOT_HEIGHT);
        writeSnapshotContract(SNAPSHOT_HEIGHT, null, null, "testnet", 0x5846);
        Kernel kernel = kernelWithStores();

        try {
            XrcEngine.create(kernel);
            fail("a snapshot from another network must be refused");
        } catch (IllegalStateException expected) {
            Throwable cause = expected.getCause() == null ? expected : expected.getCause();
            assertTrue(cause.getMessage(), cause.getMessage().contains("network mismatch"));
        }
    }

    @Test
    public void testSnapshotChainIdMismatchIsRefused() throws Exception {
        prepareConfig(true, SNAPSHOT_HEIGHT);
        writeSnapshotContract(SNAPSHOT_HEIGHT, null, null, "devnet", 22596);
        Kernel kernel = kernelWithStores();

        try {
            XrcEngine.create(kernel);
            fail("a snapshot from another chain id must be refused");
        } catch (IllegalStateException expected) {
            Throwable cause = expected.getCause() == null ? expected : expected.getCause();
            assertTrue(cause.getMessage(), cause.getMessage().contains("chain id mismatch"));
        }
    }

    @Test
    public void testStaleSnapshotContractStateIsRefused() throws Exception {
        prepareConfig(true, SNAPSHOT_HEIGHT);
        writeSnapshotContract(SNAPSHOT_HEIGHT - 1);
        Kernel kernel = kernelWithStores();

        try {
            XrcEngine.create(kernel);
            fail("a snapshot whose CONTRACT state is behind the snapshot height must be refused");
        } catch (IllegalStateException expected) {
            Throwable cause = expected.getCause() == null ? expected : expected.getCause();
            assertTrue(cause.getMessage(), cause.getMessage().contains("stale or partial"));
        }
    }

    @Test
    public void testSnapshotWithoutContractDatabaseIsRefused() throws Exception {
        prepareConfig(true, SNAPSHOT_HEIGHT);
        Path snapshotDir = SnapshotManifest.directory(dir.toString());
        Files.createDirectories(snapshotDir);
        new SnapshotManifest(SNAPSHOT_HEIGHT, 1234567L, true, SNAPSHOT_HEIGHT).write(snapshotDir);
        Kernel kernel = kernelWithStores();

        try {
            XrcEngine.create(kernel);
            fail("a snapshot without the CONTRACT database must be refused");
        } catch (IllegalStateException expected) {
            Throwable cause = expected.getCause() == null ? expected : expected.getCause();
            assertTrue(cause.getMessage(), cause.getMessage().contains("CONTRACT"));
        }
    }

    @Test
    public void testSnapshotNodeRestartsWithLiveStateAfterAdvancingOneBlock() throws Exception {
        prepareConfig(true, SNAPSHOT_HEIGHT);
        String digest = "33".repeat(32);
        writeSnapshotContract(SNAPSHOT_HEIGHT, digest, digest, "devnet", 0x5846);

        Kernel kernel = kernelWithStores();
        XrcEngine engine = XrcEngine.create(kernel);
        assertEquals(SNAPSHOT_HEIGHT, engine.getLastAppliedHeight());
        kernel.getBlockStore().setSnapshotBoot();

        BlockInfo info = new BlockInfo();
        info.setHeight(SNAPSHOT_HEIGHT + 1);
        Block mainBlock = Mockito.mock(Block.class);
        Mockito.when(mainBlock.getInfo()).thenReturn(info);
        XrcBlockContext context = engine.beginBlock(mainBlock);
        engine.finishBlock(context);
        Bytes32 advancedDigest = engine.getStateDigest();
        assertNotEquals("an empty block must advance the gas digest",
                Bytes32.wrap(new byte[32]), advancedDigest);
        assertEquals(SNAPSHOT_HEIGHT + 1, engine.getLastAppliedHeight());

        closeStores();

        Kernel reopened = kernelWithStores();
        XrcEngine restarted = XrcEngine.create(reopened);
        assertEquals("the advanced live state must survive a restart",
                SNAPSHOT_HEIGHT + 1, restarted.getLastAppliedHeight());
        assertEquals(advancedDigest, restarted.getStateDigest());
    }

    @Test
    public void testAdvancedLiveStateIsCheckedAgainstItsLiveCheckpoint() throws Exception {
        prepareConfig(true, SNAPSHOT_HEIGHT);
        String digest = "33".repeat(32);
        writeSnapshotContract(SNAPSHOT_HEIGHT, digest, digest, "devnet", 0x5846);

        Kernel kernel = kernelWithStores();
        XrcEngine engine = XrcEngine.create(kernel);
        kernel.getBlockStore().setSnapshotBoot();
        BlockInfo info = new BlockInfo();
        info.setHeight(SNAPSHOT_HEIGHT + 1);
        Block mainBlock = Mockito.mock(Block.class);
        Mockito.when(mainBlock.getInfo()).thenReturn(info);
        engine.finishBlock(engine.beginBlock(mainBlock));
        closeStores();

        RocksdbKVSource live = new RocksdbKVSource("CONTRACT");
        live.setConfig(config);
        live.init();
        try {
            new XrcContractStore(live).putMeta(XrcContractStore.META_STATE_DIGEST,
                    org.bouncycastle.util.encoders.Hex.decode("44".repeat(32)));
        } finally {
            live.close();
        }

        Kernel reopened = kernelWithStores();
        try {
            XrcEngine.create(reopened);
            fail("a live state that does not match its checkpoint must be refused");
        } catch (IllegalStateException expected) {
            Throwable cause = expected.getCause() == null ? expected : expected.getCause();
            assertTrue(cause.getMessage(), cause.getMessage().contains("live CONTRACT state digest mismatch"));
        }
    }

    @Test
    public void testNetworkMismatchIsRefusedBeforeImportWhenXrcIsDisabled() throws Exception {
        prepareConfig(true, SNAPSHOT_HEIGHT);
        config.setXrcEnabled(false);
        writeSnapshotContract(SNAPSHOT_HEIGHT, null, null, "testnet", 0x5846);
        Kernel kernel = kernelWithStores();
        AddressStore addressStore = Mockito.mock(AddressStore.class);
        kernel.setAddressStore(addressStore);

        try {
            new BlockchainImpl(kernel);
            fail("a snapshot from another network must be refused even when XRC is disabled");
        } catch (IllegalStateException expected) {
            Throwable cause = expected.getCause() == null ? expected : expected.getCause();
            assertTrue(cause.getMessage(), cause.getMessage().contains("network mismatch"));
        }
        Mockito.verifyNoInteractions(addressStore);
    }
}
