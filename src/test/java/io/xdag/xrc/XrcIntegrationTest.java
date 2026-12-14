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
import io.xdag.config.Config;
import io.xdag.config.DevnetConfig;
import io.xdag.core.Address;
import io.xdag.core.Block;
import io.xdag.core.BlockchainImpl;
import io.xdag.core.ImportResult;
import io.xdag.core.XAmount;
import io.xdag.core.XUnit;
import io.xdag.core.XdagField;
import io.xdag.crypto.SampleKeys;
import io.xdag.crypto.keys.AddressUtils;
import io.xdag.crypto.keys.ECKeyPair;
import io.xdag.db.AddressStore;
import io.xdag.db.BlockStore;
import io.xdag.db.TransactionHistoryStore;
import io.xdag.db.rocksdb.AddressStoreImpl;
import io.xdag.db.rocksdb.BlockStoreImpl;
import io.xdag.db.rocksdb.DatabaseFactory;
import io.xdag.db.rocksdb.DatabaseName;
import io.xdag.db.rocksdb.KVSource;
import io.xdag.db.rocksdb.OrphanBlockStoreImpl;
import io.xdag.db.rocksdb.RocksdbFactory;
import io.xdag.utils.XdagTime;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes32;
import org.apache.tuweni.units.bigints.UInt64;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.Mockito;

import java.io.File;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static io.xdag.core.XdagField.FieldType.XDAG_FIELD_OUT;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * End to end tests: build an XRC transaction, connect the payload and transaction blocks to a
 * real {@link BlockchainImpl}, apply it through a main block and verify contract state, then
 * unwind the main block and verify that the state was rolled back.
 *
 * <p>Bytecode used in this test:</p>
 * <pre>
 *   return42 runtime: 602a60005260206000f3
 *   storage runtime : 60003560005560005460005260206000f3
 *   revert runtime  : 60006000fd
 * </pre>
 */
public class XrcIntegrationTest {

    private static final String RETURN42_RUNTIME = "602a60005260206000f3";
    private static final String RETURN42_INIT = "600a600c600039600a6000f3" + RETURN42_RUNTIME;
    private static final String STORAGE_RUNTIME = "60003560005560005460005260206000f3";
    private static final String STORAGE_INIT = "6011600c60003960116000f3" + STORAGE_RUNTIME;
    private static final String REVERT_RUNTIME = "60006000fd";
    private static final String REVERT_INIT = "6005600c60003960056000f3" + REVERT_RUNTIME;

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
    private long nextTimestamp;
    private Block lastMain;
    private Bytes miner20;

    @Before
    public void setUp() throws Exception {
        config = new DevnetConfig();
        config.getNodeSpec().setStoreDir(root.newFolder().getAbsolutePath());
        config.getNodeSpec().setStoreBackupDir(root.newFolder().getAbsolutePath());
        config.setXrcEnabled(true);
        config.setXrcActivationHeight(0);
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

        BlockStore blockStore = new BlockStoreImpl(
                dbFactory.getDB(DatabaseName.INDEX),
                dbFactory.getDB(DatabaseName.TIME),
                dbFactory.getDB(DatabaseName.BLOCK),
                dbFactory.getDB(DatabaseName.TXHISTORY));
        blockStore.reset();
        kernel.setBlockStore(blockStore);

        kernel.setOrphanBlockStore(new OrphanBlockStoreImpl(dbFactory.getDB(DatabaseName.ORPHANIND), kernel));
        kernel.getOrphanBlockStore().reset();

        addressStore = new AddressStoreImpl(dbFactory.getDB(DatabaseName.ADDRESS));
        addressStore.reset();
        kernel.setAddressStore(addressStore);
        kernel.setTxHistoryStore(Mockito.mock(TransactionHistoryStore.class));

        engine = XrcEngine.create(kernel);
        assertNotNull(engine);
        kernel.setXrcEngine(engine);

        blockchain = new BlockchainImpl(kernel);
        kernel.setBlockchain(blockchain);
        blockchain.stopCheckMain();
        // Keep the test chain deterministic: only the main blocks created by the test helper
        // are applied, payload/transaction blocks must not be promoted automatically.
        blockchain.getXdagTopStatus().setTopDiff(BigInteger.valueOf(Long.MAX_VALUE));

        service = new XrcService(kernel);
        sender20 = AddressUtils.toBytesAddress(key.getPublicKey());
        org.apache.tuweni.bytes.MutableBytes miner = org.apache.tuweni.bytes.MutableBytes.create(20);
        miner.fill((byte) 0x55);
        miner20 = miner;
        // fund the sender with 1000 XDAG (native ledger units)
        addressStore.setBalanceRaw(sender20.toArray(), UInt64.valueOf(1000L << 32));
        nextTimestamp = XdagTime.getCurrentTimestamp();
    }

    @After
    public void tearDown() {
        try {
            if (blockchain != null) {
                blockchain.stopCheckMain();
            }
            if (dbFactory != null) {
                dbFactory.close();
            }
        } finally {
            if (wallet != null) {
                try {
                    wallet.delete();
                } catch (Exception ignored) {
                    // best effort cleanup
                }
            }
        }
    }

    @Test
    public void testDeployAndCallContractReturningConstant() throws Exception {
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray(), XAmount.ZERO);
        connectAndApply(deploy);

        Bytes contract = deploy.getContractAddress();
        Bytes code = engine.getCode(contract);
        assertEquals(Bytes.fromHexString(RETURN42_RUNTIME), code);

        XrcExecutionResult call = engine.call(sender20, contract, Bytes.EMPTY, 200_000, 0, false);
        assertTrue(call.getError(), call.isSuccess());
        assertEquals(42, call.getReturnData().toUnsignedBigInteger().intValue());

        XrcReceipt receipt = engine.getReceipt(deploy.getTransactionBlock().getHashLow());
        assertNotNull(receipt);
        assertTrue(receipt.isSuccess());
        assertEquals(XrcOp.CREATE, receipt.getOp());
        assertTrue(receipt.getGasUsed() > 0);
    }

    @Test
    public void testReadOnlyQueriesDoNotMutateTheAddressStore() throws Exception {
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000,
                engine.getSuggestedGasPrice(), 0, Bytes.fromHexString(RETURN42_INIT).toArray());
        connectAndApply(deploy);
        Bytes contract = deploy.getContractAddress();

        org.apache.tuweni.bytes.MutableBytes unknownBytes = org.apache.tuweni.bytes.MutableBytes.create(20);
        unknownBytes.fill((byte) 0x7a);
        Bytes unknown = Bytes.wrap(unknownBytes);

        long addressSizeBefore = addressStore.getAddressSize().toLong();
        XAmount sumBefore = addressStore.getAllBalance();
        UInt64 senderNonceBefore = addressStore.getExecutedNonceNum(sender20.toArray());

        // A read-only call with a value transfer executes entirely in an in-memory overlay.
        XrcExecutionResult call = engine.call(sender20, unknown, Bytes.EMPTY, 100_000, 1_000, false);
        assertTrue(call.getError(), call.isSuccess());
        // Reading a nonce of an unknown address must not create an EXECUTED_NONCE_NUM row, and the
        // zero-value account must not be inserted into the ADDRESS column family.
        assertEquals(UInt64.ZERO, addressStore.getExecutedNonceNum(unknown.toArray()));
        assertNull(addressStore.getBalanceRaw(unknown.toArray()));

        // Contract code, storage and account queries are pure reads as well.
        engine.getCode(unknown);
        engine.getStorage(unknown, Bytes32.ZERO);
        engine.getAccount(unknown);

        assertEquals(addressSizeBefore, addressStore.getAddressSize().toLong());
        assertEquals(sumBefore, addressStore.getAllBalance());
        assertEquals(senderNonceBefore, addressStore.getExecutedNonceNum(sender20.toArray()));
        assertNull(addressStore.getBalanceRaw(unknown.toArray()));
        assertEquals(Bytes.EMPTY, engine.getCode(unknown));
    }

    @Test
    public void testContractStorageIsPersistedAndCallable() throws Exception {
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(STORAGE_INIT).toArray(), XAmount.ZERO);
        connectAndApply(deploy);
        Bytes contract = deploy.getContractAddress();
        assertEquals(Bytes.fromHexString(STORAGE_RUNTIME), engine.getCode(contract));

        byte[] callData = new byte[32];
        callData[31] = 7;
        XrcService.Submission call = service.call(key, UInt64.valueOf(2), contract, callData,
                300_000, 0, XAmount.ZERO);
        connectAndApply(call);

        assertNotNull(engine.getStorage(contract, Bytes32.ZERO));
        assertEquals(7, engine.getStorage(contract, Bytes32.ZERO).intValue());
        XrcReceipt receipt = engine.getReceipt(call.getTransactionBlock().getHashLow());
        assertNotNull(receipt);
        assertTrue(receipt.isSuccess());

        // read only call sees the same value (the runtime stores calldata[0] then returns slot 0)
        XrcExecutionResult read = engine.call(sender20, contract, Bytes.wrap(callData), 200_000, 0, false);
        assertTrue(read.getError(), read.isSuccess());
        assertEquals(7, read.getReturnData().toUnsignedBigInteger().intValue());
    }

    @Test
    public void testRevertingContractDoesNotChangeState() throws Exception {
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(REVERT_INIT).toArray(), XAmount.ZERO);
        connectAndApply(deploy);
        Bytes contract = deploy.getContractAddress();
        assertEquals(Bytes.fromHexString(REVERT_RUNTIME), engine.getCode(contract));
        Bytes32 digestBefore = engine.getStateDigest();

        byte[] callData = new byte[32];
        callData[31] = 1;
        XrcService.Submission call = service.call(key, UInt64.valueOf(2), contract, callData,
                300_000, 0, XAmount.ZERO);
        connectAndApply(call);

        XrcReceipt receipt = engine.getReceipt(call.getTransactionBlock().getHashLow());
        assertNotNull(receipt);
        assertFalse(receipt.isSuccess());
        assertFalse(receipt.getError().isEmpty());
        // gas is still charged on revert, so the balance digest advances even though the
        // contract code and storage stay untouched
        assertTrue(receipt.getFeePaid() > 0);
        assertEquals(Bytes.fromHexString(REVERT_RUNTIME), engine.getCode(contract));
        assertNotEquals(digestBefore, engine.getStateDigest());
    }

    @Test
    public void testOutOfGasIsDeterministicFailure() throws Exception {
        String loopRuntime = "5b600056";
        String loopInit = "6004600c60003960046000f3" + loopRuntime;
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(loopInit).toArray(), XAmount.ZERO);
        connectAndApply(deploy);
        Bytes contract = deploy.getContractAddress();
        Bytes32 digestBefore = engine.getStateDigest();

        XrcService.Submission call = service.call(key, UInt64.valueOf(2), contract, new byte[0],
                100_000, 0, XAmount.ZERO);
        connectAndApply(call);

        XrcReceipt receipt = engine.getReceipt(call.getTransactionBlock().getHashLow());
        assertNotNull(receipt);
        assertFalse(receipt.isSuccess());
        assertTrue(receipt.getFeePaid() > 0);
        assertNotEquals(digestBefore, engine.getStateDigest());
    }

    @Test
    public void testMainChainUnwindRollsBackContractStateAndBalance() throws Exception {
        UInt64 balanceBefore = addressStore.getBalanceRaw(sender20.toArray());
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(STORAGE_INIT).toArray(), XAmount.ZERO);
        Block main1 = connectAndApply(deploy);
        Bytes contract = deploy.getContractAddress();
        assertTrue(engine.getCode(contract).size() > 0);

        byte[] callData = new byte[32];
        callData[31] = 9;
        XrcService.Submission call = service.call(key, UInt64.valueOf(2), contract, callData,
                300_000, 0, XAmount.ZERO);
        Block main2 = connectAndApply(call);
        assertNotEquals(Bytes32.ZERO, engine.getStateDigest());
        assertTrue(engine.getCode(contract).size() > 0);

        // simulate a re-organization: the last main block is disconnected first
        blockchain.unSetMain(main2);
        blockchain.unSetMain(main1);

        assertEquals(Bytes.EMPTY, engine.getCode(contract));
        assertNull(engine.getStorage(contract, Bytes32.ZERO));
        assertEquals(Bytes32.ZERO, engine.getStateDigest());
        assertNull(engine.getReceipt(deploy.getTransactionBlock().getHashLow()));
        assertNull(engine.getReceipt(call.getTransactionBlock().getHashLow()));
        // the ledger must be restored as well (the transaction input was refunded on unwind)
        assertEquals(balanceBefore, addressStore.getBalanceRaw(sender20.toArray()));
        assertFalse("unwinding ordinary chain blocks must not poison the contract engine",
                engine.isStateCorrupted());
    }

    @Test
    public void testRevertIgnoresBlocksThatAreNotXrcTransactions() throws Exception {
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray(), XAmount.ZERO);
        Block main = connectAndApply(deploy);
        Bytes32 digestBefore = engine.getStateDigest();

        // Reverting a main block, a payload block or an ordinary link block is part of every
        // reorganization. None of them owns contract state and none may mark the engine corrupt.
        engine.revert(main);
        engine.revert(deploy.getPayloadBlocks().get(0));

        assertFalse(engine.isStateCorrupted());
        assertEquals(digestBefore, engine.getStateDigest());
        assertNotNull(engine.getReceipt(deploy.getTransactionBlock().getHashLow()));
    }

    @Test
    public void testRevertOfFailedTransactionWithoutJournalRemovesItsReceipt() throws Exception {
        XrcService.Submission submission = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray(), XAmount.ZERO);
        Block tx = submission.getTransactionBlock();
        XrcReceipt receipt = new XrcReceipt(tx.getHashLow().toArray(), new byte[32], 1,
                sender20.toArray(), Bytes.EMPTY.toArray(), XrcOp.CREATE, false, 0, 0, 0, 0, 0, 0,
                Bytes.EMPTY, new ArrayList<>(), "rejected before execution");
        engine.getContractStore().put(
                XrcContractStore.receiptKey(tx.getHashLow()), receipt.serialize());

        engine.revert(tx);

        assertFalse("a failed transaction with no state change must not be treated as corruption",
                engine.isStateCorrupted());
        assertNull(engine.getContractStore().get(XrcContractStore.receiptKey(tx.getHashLow())));
    }



    @Test
    public void testGasFeeIsPaidToTheMiner() throws Exception {
        BigInteger senderBefore = engine.getLedger().getBalance(sender20);
        BigInteger minerBefore = engine.getLedger().getBalance(miner20);
        long depositBefore = engine.getStorageDepositPool();
        long gasPrice = 300L;

        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, gasPrice, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray());
        connectAndApply(deploy);

        XrcReceipt receipt = engine.getReceipt(deploy.getTransactionBlock().getHashLow());
        assertNotNull(receipt);
        assertTrue(receipt.isSuccess());
        assertEquals(gasPrice, receipt.getGasPrice());
        assertEquals(receipt.getGasUsed() * gasPrice, receipt.getFeePaid());
        assertEquals(receipt.getFeePaid(), receipt.getFeeBurned() + receipt.getMinerFee());
        assertTrue(receipt.getFeeBurned() > 0);
        assertTrue(receipt.getMinerFee() > 0);

        BigInteger fee = BigInteger.valueOf(receipt.getFeePaid());
        BigInteger minerFee = BigInteger.valueOf(receipt.getMinerFee());
        assertEquals(minerBefore.add(minerFee), engine.getLedger().getBalance(miner20));
        BigInteger deposit = BigInteger.valueOf(engine.getStorageDepositPool() - depositBefore);
        assertEquals(senderBefore.subtract(fee).subtract(deposit),
                engine.getLedger().getBalance(sender20));
    }

    @Test
    public void testMinerGasBidUsesTheTipAboveTheBaseFee() throws Exception {
        long gasLimit = 10_000_000L;
        long gasPrice = 400L;
        long baseFee = engine.getBaseFee();
        XrcService.Submission submission = service.deploy(key, UInt64.ONE, gasLimit,
                gasPrice, 0, Bytes.fromHexString(RETURN42_INIT).toArray());
        connectPayloadsAndTransaction(submission);

        // The base fee is burned, so only (gasPrice - baseFee) * gasLimit is revenue for the
        // miner. Ordering by gasLimit * gasPrice would overvalue a low-tip transaction.
        long expectedTipNano = XrcEngine.nativeToNano((gasPrice - baseFee) * gasLimit);
        assertEquals(XAmount.of(expectedTipNano), engine.gasBid(submission.getTransactionBlock()));
        assertEquals(gasLimit, engine.gasLimitOf(submission.getTransactionBlock()));
    }

    @Test
    public void testClosedAccountingForBurnedFeesAndDeposits() throws Exception {
        // Seed the aggregate with a realistic positive baseline: the test funds the sender
        // directly through setBalanceRaw, which bypasses AMOUNT_SUM.
        addressStore.updateAllBalance(XAmount.of(1000, XUnit.XDAG));
        XAmount sumBefore = addressStore.getAllBalance();
        long burnedBefore = engine.getBurnedSupplyNative();

        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 400L, 0,
                Bytes.fromHexString(STORAGE_INIT).toArray());
        Block main = connectAndApply(deploy);

        XrcReceipt receipt = engine.getReceipt(deploy.getTransactionBlock().getHashLow());
        assertNotNull(receipt);
        assertTrue(receipt.isSuccess());
        long burned = receipt.getFeeBurned();
        long deposit = engine.getStorageDepositPool();
        assertTrue("the base fee must be burned", burned > 0);
        assertTrue("new storage must be covered by a deposit", deposit > 0);

        // AMOUNT_SUM mirrors the actual address balances: burned fees disappear from the supply
        // and deposits move native units into the protocol deposit pool.
        long expectedDelta = burned + deposit;
        assertEquals(sumBefore.subtract(XAmount.ofXAmount(expectedDelta)), addressStore.getAllBalance());
        assertEquals(burnedBefore + burned, engine.getBurnedSupplyNative());
        assertEquals(XAmount.ofXAmount(burned), blockchain.getBurnedSupply());
        // getSupply now reports the supply net of the burned base fee.
        assertTrue(blockchain.getSupply(blockchain.getLatestMainBlockNumber())
                .compareTo(blockchain.getBurnedSupply()) > 0);

        // The miner tip is part of the main block fee that pools and explorers read.
        assertEquals(XAmount.ofXAmount(receipt.getMinerFee()), main.getFee());

        // A reorg restores the accounting exactly.
        blockchain.unSetMain(main);
        assertEquals(sumBefore, addressStore.getAllBalance());
        assertEquals(burnedBefore, engine.getBurnedSupplyNative());
        assertEquals(XAmount.ZERO, blockchain.getBurnedSupply());
    }

    @Test
    public void testBaseFeeMovesWithBlockUsageAndIsRestoredOnUnwind() throws Exception {
        assertEquals(XrcConstants.INITIAL_BASE_FEE, engine.getBaseFee());

        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 300L, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray());
        Block main = connectAndApply(deploy);

        long gasUsed = engine.getLastBlockGasUsed();
        assertTrue(gasUsed > 0);
        long expected = XrcGasMarket.nextBaseFee(XrcConstants.INITIAL_BASE_FEE, gasUsed);
        assertEquals(expected, engine.getBaseFee());
        assertTrue("an under-full block must lower the base fee", expected < XrcConstants.INITIAL_BASE_FEE);

        BigInteger minerAfterApply = engine.getLedger().getBalance(miner20);
        blockchain.unSetMain(main);
        assertEquals(XrcConstants.INITIAL_BASE_FEE, engine.getBaseFee());
        assertEquals(BigInteger.ZERO, engine.getLedger().getBalance(miner20));
        assertTrue(minerAfterApply.signum() > 0);
    }

    @Test
    public void testWalletRejectsGasPriceBelowBaseFee() {
        try {
            service.deploy(key, UInt64.ONE, 1_000_000, XrcConstants.INITIAL_BASE_FEE - 1, 0,
                    Bytes.fromHexString(RETURN42_INIT).toArray());
            fail("a bid below the base fee must be rejected by the wallet");
        } catch (XrcValidationException expected) {
            assertTrue(expected.getMessage().contains("base fee"));
        }
    }

    @Test
    public void testReceiptCarriesGasPriceAndFee() throws Exception {
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 500_000, 250L, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray());
        connectAndApply(deploy);
        XrcReceipt receipt = engine.getReceipt(deploy.getTransactionBlock().getHashLow());
        assertNotNull(receipt);
        assertEquals(250L, receipt.getGasPrice());
        assertEquals(receipt.getGasUsed() * 250L, receipt.getFeePaid());
        assertEquals(receipt.getFeePaid(), receipt.getFeeBurned() + receipt.getMinerFee());
        assertTrue(receipt.getFeeBurned() > 0);
        assertTrue(receipt.getMinerFee() > 0);
    }


    @Test
    public void testForgedXrcTransactionIsRejectedBeforeMovingLedgerValue() throws Exception {
        // Build a valid payload chain, then forge a transaction remark that commits to a different
        // envelope hash. This is the audit XRC-01 shape: an "XRC1" remark must not switch off the
        // ledger fee unless the envelope and payload are fully valid.
        XrcService.Submission base = service.deploy(key, UInt64.ONE, 1_000_000, 300L, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray());
        Block head = base.getPayloadBlocks().get(0);
        ImportResult payloadResult = blockchain.tryToConnect(head);
        assertTrue(payloadResult == ImportResult.IN_MEM || payloadResult == ImportResult.EXIST);

        byte[] remark = new byte[32];
        System.arraycopy(XrcConstants.REMARK_MAGIC, 0, remark, 0, 4);
        remark[4] = XrcConstants.VERSION;
        remark[5] = XrcOp.CREATE.getCode();
        remark[6] = 0;
        remark[7] = 1;
        remark[8] = 0x7f; // deliberately wrong commitment

        MutableBytes32 senderHash = MutableBytes32.create();
        senderHash.set(8, sender20);
        MutableBytes32 recipient = MutableBytes32.create();
        recipient.set(8, miner20);
        List<Address> links = new ArrayList<>();
        links.add(new Address(senderHash, XdagField.FieldType.XDAG_FIELD_INPUT,
                XAmount.of(1L << 32), true));
        links.add(new Address(recipient, XdagField.FieldType.XDAG_FIELD_OUTPUT,
                XAmount.of(1L << 32), true));
        links.add(new Address(head.getHashLow(), XdagField.FieldType.XDAG_FIELD_OUT, XAmount.ZERO, false));
        Block forged = Block.withRawRemark(config, XdagTime.getCurrentTimestamp(), links, null, false,
                List.of(key), remark, 0, XAmount.ZERO, UInt64.valueOf(2));
        forged.signOut(key);

        BigInteger senderBefore = engine.getLedger().getBalance(sender20);
        ImportResult result = blockchain.tryToConnect(forged);
        assertEquals(ImportResult.INVALID_BLOCK, result);
        assertTrue(result.getErrorInfo().toLowerCase().contains("xrc"));
        assertEquals(senderBefore, engine.getLedger().getBalance(sender20));
    }

    @Test
    public void testValidXrcTransactionWithLedgerValueIsRejected() throws Exception {
        XrcService.Submission base = service.deploy(key, UInt64.ONE, 1_000_000, 300L, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray());
        Block head = base.getPayloadBlocks().get(0);
        ImportResult payloadResult = blockchain.tryToConnect(head);
        assertTrue(payloadResult == ImportResult.IN_MEM || payloadResult == ImportResult.EXIST);

        byte[] remark = new byte[32];
        System.arraycopy(XrcConstants.REMARK_MAGIC, 0, remark, 0, 4);
        remark[4] = XrcConstants.VERSION;
        remark[5] = XrcOp.CREATE.getCode();
        remark[6] = 0;
        remark[7] = 1;
        System.arraycopy(base.getEnvelope().getHash().toArray(), 0, remark, 8, 24);

        MutableBytes32 senderHash = MutableBytes32.create();
        senderHash.set(8, sender20);
        MutableBytes32 recipient = MutableBytes32.create();
        recipient.set(8, miner20);
        List<Address> links = new ArrayList<>();
        links.add(new Address(senderHash, XdagField.FieldType.XDAG_FIELD_INPUT,
                XAmount.of(1L << 32), true));
        links.add(new Address(recipient, XdagField.FieldType.XDAG_FIELD_OUTPUT,
                XAmount.of(1L << 32), true));
        links.add(new Address(head.getHashLow(), XdagField.FieldType.XDAG_FIELD_OUT, XAmount.ZERO, false));
        Block tx = Block.withRawRemark(config, XdagTime.getCurrentTimestamp(), links, null, false,
                List.of(key), remark, 0, XAmount.ZERO, UInt64.ONE);
        tx.signOut(key);

        ImportResult result = blockchain.tryToConnect(tx);
        assertEquals(ImportResult.INVALID_BLOCK, result);
        assertTrue(result.getErrorInfo().contains("zero-valued"));
    }

    @Test
    public void testStorageDepositIsChargedAndRefunded() throws Exception {
        long before = engine.getStorageDepositPool();
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(STORAGE_INIT).toArray(), XAmount.ZERO);
        connectAndApply(deploy);
        long afterDeploy = engine.getStorageDepositPool();
        assertTrue("new contract code must be covered by a deposit",
                afterDeploy > before);

        Bytes contract = deploy.getContractAddress();
        byte[] storeSeven = new byte[32];
        storeSeven[31] = 7;
        XrcService.Submission store = service.call(key, UInt64.valueOf(2), contract, storeSeven,
                300_000, 0, XAmount.ZERO);
        connectAndApply(store);
        long afterStore = engine.getStorageDepositPool();
        assertTrue("a new storage slot must be covered by a deposit", afterStore > afterDeploy);

        XrcService.Submission clear = service.call(key, UInt64.valueOf(3), contract, new byte[32],
                300_000, 0, XAmount.ZERO);
        connectAndApply(clear);
        long afterClear = engine.getStorageDepositPool();
        assertTrue("clearing a slot must refund its deposit", afterClear < afterStore);
        assertEquals("the refund equals the current per-byte deposit of one slot",
                0L, (afterStore - afterClear) % (32L * XrcConstants.STORAGE_DEPOSIT_PER_BYTE));
    }

    @Test
    public void testCreateWorksWhenTargetAddressIsPrefunded() throws Exception {
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 300L, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray());
        // Griefing attempt from XRC-06: dust the predicted contract address before deployment.
        addressStore.setBalanceRaw(deploy.getContractAddress().toArray(), UInt64.valueOf(1L));
        connectAndApply(deploy);
        XrcReceipt receipt = engine.getReceipt(deploy.getTransactionBlock().getHashLow());
        assertNotNull(receipt);
        assertTrue(receipt.getError(), receipt.isSuccess());
        assertEquals(Bytes.fromHexString(RETURN42_RUNTIME), engine.getCode(deploy.getContractAddress()));
    }

    @Test
    public void testPayloadBlocksStayInMemoryUntilReferenced() throws Exception {
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 300L, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray());
        Block payload = deploy.getPayloadBlocks().get(0);
        assertEquals(ImportResult.IN_MEM, blockchain.tryToConnect(payload));
        assertNull(kernel.getBlockStore().getBlockByHash(payload.getHashLow(), true));
        assertNotNull(blockchain.getBlockByHash(payload.getHashLow(), true));

        ImportResult txResult = blockchain.tryToConnect(deploy.getTransactionBlock());
        assertTrue(txResult == ImportResult.IMPORTED_BEST || txResult == ImportResult.IMPORTED_NOT_BEST);
        assertNotNull(kernel.getBlockStore().getBlockByHash(payload.getHashLow(), true));
    }

    @Test
    public void testDeployBundledErc20AndQueryIt() throws Exception {
        // the bundled ERC20 creation code is 6.4 KB: it exercises a 16 block payload chain
        File erc20 = new File("src/test/resources/solidity/erc20.con");
        String creationCode = Files.readString(erc20.toPath(), StandardCharsets.UTF_8).trim();
        assertTrue("erc20.con fixture missing", creationCode.length() > 10000);
        byte[] initCode = Bytes.fromHexString(creationCode).toArray();

        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 8_000_000, 0, initCode, XAmount.ZERO);
        assertEquals(16, deploy.getPayloadBlocks().size());
        connectAndApply(deploy);

        Bytes contract = deploy.getContractAddress();
        assertTrue(engine.getCode(contract).size() > 5000);

        // totalSupply() = 0x18160ddd
        XrcExecutionResult totalSupply = engine.call(sender20, contract,
                Bytes.fromHexString("0x18160ddd"), 500_000, 0, false);
        assertTrue(totalSupply.getError(), totalSupply.isSuccess());
        assertEquals(new BigInteger("100000000000000000000000000"),
                totalSupply.getReturnData().toUnsignedBigInteger());

        // balanceOf(address) = 0x70a08231 + the address that the constructor credited
        Bytes balanceOf = Bytes.fromHexString("0x70a0823100000000000000000000000023a6049381fd2cfb0661d9de206613b83d53d7df");
        XrcExecutionResult balance = engine.call(sender20, contract, balanceOf, 500_000, 0, false);
        assertTrue(balance.getError(), balance.isSuccess());
        assertEquals(new BigInteger("100000000000000000000000000"),
                balance.getReturnData().toUnsignedBigInteger());

        XrcReceipt receipt = engine.getReceipt(deploy.getTransactionBlock().getHashLow());
        assertNotNull(receipt);
        assertTrue(receipt.isSuccess());
        assertTrue(receipt.getGasUsed() > 0);
    }


    @Test
    public void testUncommittedJournalIsRolledBackOnRecovery() throws Exception {
        // deploy something so that the state digest is non zero
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray(), XAmount.ZERO);
        connectAndApply(deploy);

        org.apache.tuweni.bytes.MutableBytes dummyMutable = org.apache.tuweni.bytes.MutableBytes.create(20);
        dummyMutable.fill((byte) 0x33);
        Bytes dummy = dummyMutable;
        byte[] oldDigest = engine.getStateDigest().toArray();
        byte[] newDigest = new byte[32];
        newDigest[0] = 1;
        byte[] txHash = new byte[32];
        txHash[0] = 9;
        List<XrcJournal.Entry> entries = new ArrayList<>();
        entries.add(XrcJournal.Entry.state(XrcContractStore.accountKey(dummy), null));
        entries.add(XrcJournal.Entry.balance(dummy.toArray(), null));
        XrcJournal journal = new XrcJournal(txHash, new byte[32], 7, oldDigest, newDigest, entries);
        engine.getContractStore().put(XrcContractStore.journalKey(Bytes.wrap(txHash)), journal.serialize());
        // simulate a balance write that happened before the state batch was committed
        addressStore.setBalanceRaw(dummy.toArray(), UInt64.valueOf(123));

        engine.recoverPendingJournals();

        assertNull(engine.getContractStore().get(XrcContractStore.accountKey(dummy)));
        assertEquals(0, engine.getLedger().getBalance(dummy).signum());
        assertNull(engine.getContractStore().get(XrcContractStore.journalKey(Bytes.wrap(txHash))));
        assertEquals(engine.getStateDigest().toArray()[0], oldDigest[0]);
    }

    @Test
    public void testCommittedJournalSurvivesRecovery() throws Exception {
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray(), XAmount.ZERO);
        connectAndApply(deploy);

        byte[] currentDigest = engine.getStateDigest().toArray();
        byte[] txHash = new byte[32];
        txHash[0] = 11;
        List<XrcJournal.Entry> entries = new ArrayList<>();
        XrcJournal journal = new XrcJournal(txHash, new byte[32], 8, new byte[32], currentDigest, entries);
        engine.getContractStore().put(XrcContractStore.journalKey(Bytes.wrap(txHash)), journal.serialize());
        // simulate a lost last-journal marker
        engine.getContractStore().delete(XrcContractStore.metaKey(XrcContractStore.META_LAST_JOURNAL));

        engine.recoverPendingJournals();

        assertNotNull(engine.getContractStore().get(XrcContractStore.journalKey(Bytes.wrap(txHash))));
        assertEquals(Bytes.wrap(txHash), Bytes.wrap(engine.getContractStore()
                .getMeta(XrcContractStore.META_LAST_JOURNAL)));
        engine.getContractStore().delete(XrcContractStore.journalKey(Bytes.wrap(txHash)));
    }

    @Test
    public void testInconsistentJournalFailsStop() throws Exception {
        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray(), XAmount.ZERO);
        connectAndApply(deploy);

        byte[] current = engine.getStateDigest().toArray();
        byte[] oldDigest = current.clone();
        oldDigest[0] ^= 0x11;
        byte[] newDigest = current.clone();
        newDigest[0] ^= 0x22;
        byte[] txHash = new byte[32];
        txHash[0] = 12;
        XrcJournal journal = new XrcJournal(txHash, new byte[32],
                engine.getLastAppliedHeight() + 1, oldDigest, newDigest, new ArrayList<>());
        engine.getContractStore().put(XrcContractStore.journalKey(Bytes.wrap(txHash)),
                journal.serialize());

        engine.recoverPendingJournals();

        assertTrue(engine.isStateCorrupted());
        assertNotNull(engine.getContractStore().get(XrcContractStore.journalKey(Bytes.wrap(txHash))));
        engine.getContractStore().delete(XrcContractStore.journalKey(Bytes.wrap(txHash)));
    }

    @Test
    public void testPayloadsAreNotPersistedBeforeTransactionApply() throws Exception {
        XrcService.Submission submission = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray(), XAmount.ZERO);
        List<Block> payloads = submission.getPayloadBlocks();
        for (int i = payloads.size() - 1; i >= 0; i--) {
            ImportResult result = blockchain.tryToConnect(payloads.get(i));
            assertEquals(ImportResult.IN_MEM, result);
        }
        for (Block payload : payloads) {
            assertNull("payload must stay in the pool until the transaction is applied",
                    kernel.getBlockStore().getBlockByHash(payload.getHashLow(), true));
        }
        assertNull(kernel.getBlockStore()
                .getBlockByHash(submission.getTransactionBlock().getHashLow(), true));

        connectAndApply(submission);

        for (Block payload : payloads) {
            assertNotNull("promoted payloads must be persisted",
                    kernel.getBlockStore().getBlockByHash(payload.getHashLow(), true));
        }
    }

    @Test
    public void testInsufficientBalanceIsRejectedAtAdmission() throws Exception {
        XrcService.Submission submission = service.deploy(key, UInt64.ONE, 1_000_000,
                Long.MAX_VALUE, Bytes.fromHexString(RETURN42_INIT).toArray());
        List<Block> payloads = submission.getPayloadBlocks();
        for (int i = payloads.size() - 1; i >= 0; i--) {
            blockchain.tryToConnect(payloads.get(i));
        }

        XrcEngine.TxValidation validation = engine.validateTransaction(submission.getTransactionBlock());

        assertFalse(validation.isValid());
        assertTrue(validation.getError(), validation.getError().contains("insufficient balance"));

        assertEquals(ImportResult.INVALID_BLOCK,
                blockchain.tryToConnect(submission.getTransactionBlock()));
        for (Block payload : payloads) {
            assertNull("a rejected transaction must not persist its payloads",
                    kernel.getBlockStore().getBlockByHash(payload.getHashLow(), true));
        }
    }

    @Test
    public void testMissingJournalMarksCorruptedAndBlocksRestart() throws Exception {
        XrcService.Submission submission = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray(), XAmount.ZERO);
        connectAndApply(submission);
        byte[] txHash = submission.getTransactionBlock().getHashLow().toArray();

        engine.getContractStore().delete(XrcContractStore.journalKey(Bytes.wrap(txHash)));
        engine.revert(submission.getTransactionBlock());

        assertTrue(engine.isStateCorrupted());
        assertNotNull(engine.getContractStore().getMeta(XrcContractStore.META_STATE_CORRUPTED));
        try {
            XrcEngine.create(kernel);
            fail("a restart with a corruption marker must be refused");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("XRC"));
        }

        ImportResult result = blockchain.tryToConnect(new Block(lastMain.getXdagBlock()));
        assertEquals(ImportResult.INVALID_BLOCK, result);
        assertTrue(result.getErrorInfo(), result.getErrorInfo().contains("corrupted"));
    }

    @Test
    public void testMissingPayloadAtApplyTimeStopsTheEngineInsteadOfFailingTheReceipt() throws Exception {
        XrcService.Submission submission = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray(), XAmount.ZERO);
        connectPayloadsAndTransaction(submission);

        // Corrupt the local block store after admission: the transaction block still exists but
        // its signed payload chain is no longer complete.
        Block head = submission.getPayloadBlocks().get(0);
        assertTrue(kernel.getBlockStore().deletePayloadBlock(head.getHashLow()));

        mineMainBlock(submission.getTransactionBlock());

        assertTrue("missing payload data at apply time must fail stop",
                engine.isStateCorrupted());
        assertNull("a corrupted apply must not leave a success/failure receipt as if it ran",
                engine.getReceipt(submission.getTransactionBlock().getHashLow()));
    }

    @Test
    public void testStateWriteFailureMarksTheEngineCorrupted() throws Exception {
        ToggleBatchKVSource failingSource = new ToggleBatchKVSource(engine.getContractStore().getDb());
        java.lang.reflect.Field storeField = XrcEngine.class.getDeclaredField("contractStore");
        storeField.setAccessible(true);
        storeField.set(engine, new XrcContractStore(failingSource));

        XrcService.Submission deploy = service.deploy(key, UInt64.ONE, 1_000_000, 0,
                Bytes.fromHexString(RETURN42_INIT).toArray(), XAmount.ZERO);
        // Fail the atomic batch after the main block has already accepted the transaction.
        failingSource.failBatches = true;
        connectAndApply(deploy);

        assertTrue("a state commit failure must stop the engine instead of continuing",
                engine.isStateCorrupted());
        assertNotNull(engine.getContractStore().getMeta(XrcContractStore.META_STATE_CORRUPTED));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /**
     * Connects payload blocks, then the transaction block, then mines a main block that carries
     * the transaction and forces it onto the main chain.
     */
    private void connectPayloadsAndTransaction(XrcService.Submission submission) {
        List<Block> payloads = new ArrayList<>(submission.getPayloadBlocks());
        for (int i = payloads.size() - 1; i >= 0; i--) {
            Block payload = payloads.get(i);
            ImportResult result = blockchain.tryToConnect(payload);
            assertTrue("payload block rejected: " + result + " " + result.getErrorInfo(),
                    result == ImportResult.IMPORTED_BEST || result == ImportResult.IMPORTED_NOT_BEST
                            || result == ImportResult.EXIST || result == ImportResult.IN_MEM);
        }
        Block tx = submission.getTransactionBlock();
        ImportResult txResult = blockchain.tryToConnect(tx);
        assertTrue("transaction block rejected: " + txResult + " " + txResult.getErrorInfo(),
                txResult == ImportResult.IMPORTED_BEST || txResult == ImportResult.IMPORTED_NOT_BEST
                        || txResult == ImportResult.EXIST);
    }

    private Block connectAndApply(XrcService.Submission submission) {
        connectPayloadsAndTransaction(submission);
        return mineMainBlock(submission.getTransactionBlock());
    }

    private Block mineMainBlock(Block tx) {
        long timestamp = Math.max(++nextTimestamp, tx.getTimestamp() + 1);
        List<Address> refs = new ArrayList<>();
        // link to the previous main block so that the test chain has a real ancestor and a
        // re-organization does not unwind unrelated blocks
        if (lastMain != null) {
            refs.add(new Address(lastMain.getHashLow(), XDAG_FIELD_OUT, XAmount.ZERO, false));
        }
        refs.add(new Address(tx.getHashLow(), XDAG_FIELD_OUT, XAmount.ZERO, false));
        MutableBytes32 coinbase = MutableBytes32.create();
        coinbase.set(8, miner20);
        refs.add(new Address(coinbase, XdagField.FieldType.XDAG_FIELD_COINBASE, XAmount.ZERO, true));
        Block main = new Block(config, timestamp, null, refs, true, null, null, -1, XAmount.ZERO, null);
        main.signOut(key);
        ImportResult mainResult = blockchain.tryToConnect(main);
        assertNotEquals("main block rejected: " + mainResult.getErrorInfo(), ImportResult.INVALID_BLOCK, mainResult);
        blockchain.setMain(main);
        lastMain = main;
        return main;
    }

    /**
     * KV wrapper that lets a test inject a write-batch failure at the exact point where contract
     * state is committed.
     */
    private static final class ToggleBatchKVSource implements KVSource<byte[], byte[]> {
        private final KVSource<byte[], byte[]> delegate;
        boolean failBatches;

        private ToggleBatchKVSource(KVSource<byte[], byte[]> delegate) {
            this.delegate = delegate;
        }

        @Override
        public String getName() {
            return delegate.getName();
        }

        @Override
        public void setName(String name) {
            delegate.setName(name);
        }

        @Override
        public boolean isAlive() {
            return delegate.isAlive();
        }

        @Override
        public void init() {
            delegate.init();
        }

        @Override
        public void close() {
            delegate.close();
        }

        @Override
        public void reset() {
            delegate.reset();
        }

        @Override
        public void put(byte[] key, byte[] val) {
            delegate.put(key, val);
        }

        @Override
        public byte[] get(byte[] key) {
            return delegate.get(key);
        }

        @Override
        public void delete(byte[] key) {
            delegate.delete(key);
        }

        @Override
        public Set<byte[]> keys() {
            return delegate.keys();
        }

        @Override
        public List<byte[]> prefixKeyLookup(byte[] key) {
            return delegate.prefixKeyLookup(key);
        }

        @Override
        public void fetchPrefix(byte[] key, Function<Pair<byte[], byte[]>, Boolean> func) {
            delegate.fetchPrefix(key, func);
        }

        @Override
        public List<byte[]> prefixValueLookup(byte[] key) {
            return delegate.prefixValueLookup(key);
        }

        @Override
        public List<Pair<byte[], byte[]>> prefixKeyAndValueLookup(byte[] key) {
            return delegate.prefixKeyAndValueLookup(key);
        }

        @Override
        public void writeBatch(Map<byte[], byte[]> puts, Collection<byte[]> deletes) {
            if (failBatches) {
                throw new IllegalStateException("injected contract state write failure");
            }
            delegate.writeBatch(puts, deletes);
        }
    }
}
