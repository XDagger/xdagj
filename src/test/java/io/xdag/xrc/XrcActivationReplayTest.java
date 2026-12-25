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
import io.xdag.core.Address;
import io.xdag.core.Block;
import io.xdag.core.BlockchainImpl;
import io.xdag.core.ImportResult;
import io.xdag.core.XAmount;
import io.xdag.core.XUnit;
import io.xdag.crypto.SampleKeys;
import io.xdag.crypto.keys.AddressUtils;
import io.xdag.crypto.keys.ECKeyPair;
import io.xdag.db.AddressStore;
import io.xdag.db.TransactionHistoryStore;
import io.xdag.db.rocksdb.AddressStoreImpl;
import io.xdag.db.rocksdb.BlockStoreImpl;
import io.xdag.db.rocksdb.DatabaseFactory;
import io.xdag.db.rocksdb.DatabaseName;
import io.xdag.db.rocksdb.OrphanBlockStoreImpl;
import io.xdag.db.rocksdb.RocksdbFactory;
import io.xdag.utils.XdagTime;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.MutableBytes;
import org.apache.tuweni.bytes.MutableBytes32;
import org.apache.tuweni.units.bigints.UInt64;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.Mockito;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

import static io.xdag.core.XdagField.FieldType.XDAG_FIELD_INPUT;
import static io.xdag.core.XdagField.FieldType.XDAG_FIELD_OUTPUT;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Replay semantics around the XRC activation height: ordinary remarks that start with the XRC
 * magic must keep the legacy rules before activation, while genuine contract transactions remain
 * rejected until the activation height.
 */
public class XrcActivationReplayTest {

    private static final String RETURN42_INIT = "600a600c600039600a6000f3602a60005260206000f3";

    @Rule
    public TemporaryFolder root = new TemporaryFolder();

    private DevnetConfig config;
    private Wallet wallet;
    private Kernel kernel;
    private DatabaseFactory dbFactory;
    private AddressStore addressStore;
    private BlockchainImpl blockchain;
    private XrcEngine engine;
    private XrcService service;
    private ECKeyPair key;
    private Bytes sender20;
    private Bytes miner20;
    private long nextTimestamp;

    @Before
    public void setUp() throws Exception {
        config = new DevnetConfig();
        String dir = root.newFolder().getAbsolutePath();
        config.getNodeSpec().setStoreDir(dir);
        config.getNodeSpec().setStoreBackupDir(dir);
        config.setXrcEnabled(true);
        config.setXrcActivationHeight(100);
        config.setXrcChainId(0x5846);

        wallet = new Wallet(config);
        wallet.unlock("password");
        key = ECKeyPair.fromPrivateKey(SampleKeys.SRIVATE_KEY);
        wallet.setAccounts(List.of(key));
        wallet.flush();

        kernel = new Kernel(config, key);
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

        OrphanBlockStoreImpl orphan = new OrphanBlockStoreImpl(
                dbFactory.getDB(DatabaseName.ORPHANIND), kernel);
        orphan.start();
        kernel.setOrphanBlockStore(orphan);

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
        sender20 = AddressUtils.toBytesAddress(key.getPublicKey());
        MutableBytes miner = MutableBytes.create(20);
        miner.fill((byte) 0x55);
        miner20 = miner;
        addressStore.setBalanceRaw(sender20.toArray(), UInt64.valueOf(1000L << 32));
        nextTimestamp = XdagTime.getCurrentTimestamp();
    }

    @After
    public void tearDown() {
        if (blockchain != null) {
            blockchain.stopCheckMain();
        }
        if (dbFactory != null) {
            dbFactory.close();
        }
        if (wallet != null) {
            try {
                wallet.delete();
            } catch (Exception ignored) {
                // best effort cleanup
            }
        }
    }

    @Test
    public void testPrintableXrc1RemarkUsesLegacyRulesBeforeActivation() {
        Block tx = legacyTransaction("XRC1 invoice", UInt64.ONE);

        assertFalse("a printable memo must not be classified as an XRC transaction",
                blockchain.isXrcTx(tx));
        assertTrue("legacy fee semantics must be preserved",
                blockchain.getTxFee(tx).isPositive());

        ImportResult result = blockchain.tryToConnect(tx);
        assertNotEquals("the legacy transaction must not be rejected as a premature XRC transaction",
                ImportResult.INVALID_BLOCK, result);
    }

    @Test
    public void testPrintableRemarkIsRejectedAtTheActivationBoundary() {
        blockchain.getXdagStats().setNmain(98);
        Block before = legacyTransaction("XRC1 invoice", UInt64.ONE);
        ImportResult beforeResult = blockchain.tryToConnect(before);
        assertNotEquals("the legacy rules must still apply below the activation height",
                ImportResult.INVALID_BLOCK, beforeResult);

        blockchain.getXdagStats().setNmain(99);
        Block atBoundary = legacyTransaction("XRC1 invoice", UInt64.valueOf(2));
        ImportResult boundaryResult = blockchain.tryToConnect(atBoundary);
        assertEquals(ImportResult.INVALID_BLOCK, boundaryResult);
    }

    @Test
    public void testGenuineXrcTransactionIsRejectedBeforeActivation() throws Exception {
        Block tx = validXrcTransaction();

        ImportResult result = blockchain.tryToConnect(tx);
        assertEquals(ImportResult.INVALID_BLOCK, result);
        assertTrue(result.getErrorInfo(),
                result.getErrorInfo().contains("before the activation height"));
    }

    private Block validXrcTransaction() throws Exception {
        long activation = config.getXrcActivationHeight();
        XrcService.Submission submission;
        config.setXrcActivationHeight(0);
        try {
            submission = service.deploy(key, UInt64.ONE, 1_000_000, 300L, 0,
                    Bytes.fromHexString(RETURN42_INIT).toArray());
        } finally {
            config.setXrcActivationHeight(activation);
        }
        for (Block payload : submission.getPayloadBlocks()) {
            ImportResult result = blockchain.tryToConnect(payload);
            assertTrue("payload rejected: " + result.getErrorInfo(),
                    result == ImportResult.IMPORTED_BEST || result == ImportResult.IMPORTED_NOT_BEST
                            || result == ImportResult.EXIST || result == ImportResult.IN_MEM);
        }
        return submission.getTransactionBlock();
    }

    private Block legacyTransaction(String remark, UInt64 nonce) {
        MutableBytes32 senderHash = MutableBytes32.create();
        senderHash.set(8, sender20);
        MutableBytes32 recipient = MutableBytes32.create();
        recipient.set(8, miner20);
        List<Address> links = new ArrayList<>();
        links.add(new Address(senderHash, XDAG_FIELD_INPUT, XAmount.of(2, XUnit.XDAG), true));
        links.add(new Address(recipient, XDAG_FIELD_OUTPUT, XAmount.of(1, XUnit.XDAG), true));
        Block tx = new Block(config, ++nextTimestamp, links, null, false, List.of(key), remark,
                0, XAmount.of(100, XUnit.MILLI_XDAG), nonce);
        tx.signOut(key);
        return tx;
    }
}
