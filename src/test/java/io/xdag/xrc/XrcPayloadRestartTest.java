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
import io.xdag.config.DevnetConfig;
import io.xdag.core.Address;
import io.xdag.core.Block;
import io.xdag.core.BlockchainImpl;
import io.xdag.core.ImportResult;
import io.xdag.core.XAmount;
import io.xdag.crypto.keys.ECKeyPair;
import io.xdag.crypto.SampleKeys;
import io.xdag.db.AddressStore;
import io.xdag.db.BlockStore;
import io.xdag.db.rocksdb.DatabaseFactory;
import io.xdag.db.rocksdb.DatabaseName;
import io.xdag.db.rocksdb.AddressStoreImpl;
import io.xdag.db.rocksdb.BlockStoreImpl;
import io.xdag.db.rocksdb.OrphanBlockStoreImpl;
import io.xdag.db.rocksdb.RocksdbFactory;
import io.xdag.Wallet;
import io.xdag.db.TransactionHistoryStore;
import io.xdag.crypto.keys.AddressUtils;
import io.xdag.utils.XdagTime;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;
import org.apache.tuweni.bytes.MutableBytes32;
import org.apache.tuweni.units.bigints.UInt64;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.Mockito;

import java.math.BigInteger;
import java.nio.file.Path;
import java.util.List;

import static io.xdag.core.XdagField.FieldType.XDAG_FIELD_COINBASE;
import static io.xdag.core.XdagField.FieldType.XDAG_FIELD_OUT;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Restart and partial-promotion coverage: a node that persisted part of a payload chain and then
 * crashed must be able to finish the promotion after a restart, must not rewrite payloads that are
 * already stored, and must apply the transaction exactly once.
 */
public class XrcPayloadRestartTest {

    /** Init code that deploys 1000 zero bytes, large enough to need several payload chunks. */
    private static final String LARGE_RUNTIME = "00".repeat(1000);
    private static final String LARGE_INIT = "6103e8600c6000396103e86000f3" + LARGE_RUNTIME;

    @Rule
    public TemporaryFolder root = new TemporaryFolder();

    private final ECKeyPair key = ECKeyPair.fromPrivateKey(SampleKeys.SRIVATE_KEY);

    private DevnetConfig config;
    private Path dir;
    private Kernel kernel;
    private DatabaseFactory dbFactory;
    private BlockStore blockStore;
    private AddressStore addressStore;
    private BlockchainImpl blockchain;
    private XrcEngine engine;
    private XrcService service;

    private void open() throws Exception {
        config = new DevnetConfig();
        if (dir == null) {
            dir = root.newFolder().toPath();
        }
        config.getNodeSpec().setStoreDir(dir.toString());
        config.getNodeSpec().setStoreBackupDir(dir.toString());
        config.setWalletFilePath(dir.resolve("wallet.dat").toString());
        config.setXrcEnabled(true);
        config.setXrcActivationHeight(0);
        config.setXrcChainId(0x5846);

        Wallet wallet = new Wallet(config);
        wallet.unlock("password");
        wallet.setAccounts(List.of(key));
        wallet.flush();

        kernel = new Kernel(config, key);
        kernel.setWallet(wallet);
        dbFactory = new RocksdbFactory(config);
        kernel.setDbFactory(dbFactory);

        blockStore = new BlockStoreImpl(
                dbFactory.getDB(DatabaseName.INDEX),
                dbFactory.getDB(DatabaseName.TIME),
                dbFactory.getDB(DatabaseName.BLOCK),
                dbFactory.getDB(DatabaseName.TXHISTORY));
        blockStore.start();
        kernel.setBlockStore(blockStore);

        OrphanBlockStoreImpl orphanBlockStore = new OrphanBlockStoreImpl(dbFactory.getDB(DatabaseName.ORPHANIND), kernel);
        orphanBlockStore.start();
        kernel.setOrphanBlockStore(orphanBlockStore);

        addressStore = new AddressStoreImpl(dbFactory.getDB(DatabaseName.ADDRESS));
        addressStore.start();
        kernel.setAddressStore(addressStore);
        kernel.setTxHistoryStore(Mockito.mock(TransactionHistoryStore.class));

        engine = XrcEngine.create(kernel);
        assertNotNull(engine);
        kernel.setXrcEngine(engine);

        blockchain = new BlockchainImpl(kernel);
        kernel.setBlockchain(blockchain);
        blockchain.stopCheckMain();
        blockchain.getXdagTopStatus().setTopDiff(BigInteger.valueOf(Long.MAX_VALUE));

        service = new XrcService(kernel);
        if (addressStore.getBalanceRaw(AddressUtils.toBytesAddress(key.getPublicKey()).toArray()) == null) {
            addressStore.setBalanceRaw(AddressUtils.toBytesAddress(key.getPublicKey()).toArray(),
                    UInt64.valueOf(1000L << 32));
        }
    }

    private void close() {
        if (blockchain != null) {
            blockchain.stopCheckMain();
        }
        if (dbFactory != null) {
            dbFactory.close();
        }
    }

    @Test
    public void testPartialPromotionSurvivesRestartWithoutDuplicateWrites() throws Exception {
        open();
        XrcService.Submission submission = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(LARGE_INIT).toArray(), XAmount.ZERO);
        List<Block> payloads = submission.getPayloadBlocks();
        assertTrue("the deployment must need more than one payload chunk", payloads.size() > 2);

        // Simulate a crash after the promoter saved the head and the second chunk but before the
        // transaction block was stored. The remaining chunks only existed in the memory pool.
        blockStore.saveBlock(payloads.get(0));
        blockStore.saveBlock(payloads.get(1));
        long payloadTime = payloads.get(0).getTimestamp();
        Bytes32 head = payloads.get(0).getHashLow();
        Bytes32 last = payloads.get(payloads.size() - 1).getHashLow();
        Bytes32 missing = payloads.get(2).getHashLow();
        close();

        // Restart on the same database: the persisted prefix must survive, the untouched chunks
        // must not be resurrected from memory, and no transaction may be marked as applied.
        open();
        assertNotNull(blockStore.getBlockByHash(head, true));
        assertNotNull(blockStore.getBlockByHash(payloads.get(1).getHashLow(), true));
        assertNull("the memory pool must not survive a restart",
                blockStore.getBlockByHash(missing, true));
        assertEquals(-1, engine.getLastAppliedHeight());
        assertEquals(2, countPayloadBlocks(payloadTime));

        // A peer re-sends the missing chunks (the persisted prefix is not sent again).
        for (int i = payloads.size() - 1; i >= 2; i--) {
            ImportResult buffered = blockchain.tryToConnect(payloads.get(i));
            assertEquals(ImportResult.IN_MEM, buffered);
        }
        ImportResult txResult = blockchain.tryToConnect(submission.getTransactionBlock());
        assertTrue("transaction rejected: " + txResult.getErrorInfo(),
                txResult == ImportResult.IMPORTED_BEST || txResult == ImportResult.IMPORTED_NOT_BEST);

        // Promotion continues through the stored prefix without writing those blocks again.
        for (Block payload : payloads) {
            assertNotNull(blockStore.getBlockByHash(payload.getHashLow(), true));
        }
        assertEquals("each payload must be stored exactly once", payloads.size(),
                countPayloadBlocks(payloadTime));

        // Apply the transaction by mining a main block, then verify the receipt is persisted once.
        Block main = applyMain(submission.getTransactionBlock());
        XrcReceipt receipt = engine.getReceipt(submission.getTransactionBlock().getHashLow());
        assertNotNull(receipt);
        assertTrue(receipt.getError(), receipt.isSuccess());
        assertEquals(1000, engine.getCode(submission.getContractAddress()).size());
        assertEquals(1, engine.getLastAppliedHeight());
        assertEquals(0, engine.trackedPayloadChains());

        // Replaying the same main block must not execute the transaction a second time.
        Bytes32 digest = engine.getStateDigest();
        blockchain.tryToConnect(main);
        assertEquals(digest, engine.getStateDigest());
        assertEquals(1, engine.getLastAppliedHeight());
        close();
    }

    private long countPayloadBlocks(long timestamp) {
        return blockStore.getBlocksByTime(timestamp).stream()
                .filter(XrcPayload::isPayloadBlock)
                .count();
    }

    private Block applyMain(Block tx) {
        long timestamp = Math.max(XdagTime.getCurrentTimestamp(), tx.getTimestamp() + 1);
        MutableBytes32 coinbase = MutableBytes32.create();
        MutableBytes miner = MutableBytes.create(20);
        miner.fill((byte) 0x55);
        coinbase.set(8, miner);
        List<Address> refs = List.of(
                new Address(tx.getHashLow(), XDAG_FIELD_OUT, XAmount.ZERO, false),
                new Address(coinbase, XDAG_FIELD_COINBASE, XAmount.ZERO, true));
        Block main = new Block(config, timestamp, null, refs, true, null, null, -1,
                XAmount.ZERO, null);
        main.signOut(key);
        ImportResult result = blockchain.tryToConnect(main);
        assertTrue("main block rejected: " + result.getErrorInfo(),
                result == ImportResult.IMPORTED_BEST || result == ImportResult.IMPORTED_NOT_BEST);
        blockchain.setMain(main);
        return main;
    }
}
