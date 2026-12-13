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
import io.xdag.config.spec.XrcSpec;
import io.xdag.core.Address;
import io.xdag.core.Block;
import io.xdag.core.Blockchain;
import io.xdag.db.AddressStore;
import io.xdag.db.rocksdb.DatabaseName;
import io.xdag.db.rocksdb.KVSource;
import io.xdag.evm.DataWord;
import io.xdag.evm.chainspec.ConstantinopleSpec;
import io.xdag.evm.client.TransactionExecutor;
import io.xdag.evm.client.TransactionReceipt;
import io.xdag.evm.program.invoke.ProgramInvokeFactoryImpl;
import io.xdag.utils.BasicUtils;
import io.xdag.utils.HashUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The XRC smart contract engine.
 *
 * <p>It is the only component that mutates contract state. It is invoked from
 * {@code BlockchainImpl#applyBlock} when a previously orphan transaction block becomes part of
 * the applied main chain, and from {@code BlockchainImpl#unApplyBlock} when a re-organization
 * removes that transaction again.</p>
 *
 * <p>Execution is deterministic: the EVM specification is pinned ({@link ConstantinopleSpec}),
 * balances are integers in the native ledger unit, timestamps come from the enclosing main
 * block, and no wall-clock or host specific value is observable by contract code.</p>
 */
@Slf4j
public class XrcEngine {

    /** Pinned EVM specification of XRC v1. Changing it requires a protocol upgrade. */
    public static final String EVM_VERSION = "byzantium+constantinople";

    private final Kernel kernel;
    private final XrcSpec xrcSpec;
    private final AddressStore addressStore;
    private final io.xdag.db.BlockStore blockStore;
    private final XrcContractStore contractStore;
    private final XrcLedger ledger;
    private final ConstantinopleSpec evmSpec = new ConstantinopleSpec();

    private final int chainId;
    /** Local wallet/API policy; not used for consensus validation (see protocol caps below). */
    private final long maxGasLimit;
    private final int maxPayloadChunks;
    /** Protocol caps: fixed constants so that a misconfigured node cannot diverge. */
    private static final long PROTOCOL_MAX_GAS_LIMIT = XrcConstants.DEFAULT_MAX_GAS_LIMIT;
    private static final int PROTOCOL_MAX_PAYLOAD_CHUNKS = XrcConstants.MAX_PAYLOAD_CHUNKS;

    private final byte[] emptyDigest = new byte[32];

    private XrcEngine(Kernel kernel) {
        this.kernel = kernel;
        this.xrcSpec = kernel.getConfig().getXrcSpec();
        this.addressStore = kernel.getAddressStore();
        this.blockStore = kernel.getBlockStore();
        this.chainId = xrcSpec == null ? 0 : xrcSpec.getXrcChainId();
        this.maxGasLimit = xrcSpec == null ? XrcConstants.DEFAULT_MAX_GAS_LIMIT : xrcSpec.getXrcMaxGasLimit();
        this.maxPayloadChunks = xrcSpec == null
                ? XrcConstants.MAX_PAYLOAD_CHUNKS
                : Math.min(xrcSpec.getXrcMaxPayloadChunks(), XrcConstants.MAX_PAYLOAD_CHUNKS);
        KVSource<byte[], byte[]> db = kernel.getDbFactory().getDB(DatabaseName.CONTRACT);
        this.contractStore = new XrcContractStore(db);
        this.contractStore.init();
        this.ledger = new XrcLedger(addressStore);
        recoverPendingJournals();
        validateSnapshotCompatibility();
    }

    /**
     * A node that boots from a snapshot taken at or after the activation height cannot rebuild
     * the contract state from the chain (the pre-snapshot blocks are absent). Refuse to start in
     * that case instead of silently running with an empty contract state.
     */
    private void validateSnapshotCompatibility() {
        long activation = getActivationHeight();
        boolean snapshotEnabled = kernel.getConfig().getSnapshotSpec() != null
                && kernel.getConfig().getSnapshotSpec().isSnapshotEnabled();
        long snapshotHeight = kernel.getConfig().getSnapshotSpec() == null
                ? 0
                : kernel.getConfig().getSnapshotSpec().getSnapshotHeight();
        if (activation >= 0 && snapshotEnabled && snapshotHeight > 0 && snapshotHeight >= activation
                && getLastAppliedHeight() < activation) {
            throw new IllegalStateException("XRC activation height (" + activation
                    + ") is not after the snapshot height (" + snapshotHeight
                    + ") and the contract state database is empty; use a snapshot taken before the"
                    + " activation height or ship the CONTRACT database with the snapshot");
        }
    }

    /**
     * Creates the engine when XRC is enabled, otherwise returns {@code null}. Never throws: a
     * node that cannot initialise the contract database simply runs without contract execution
     * and logs a fatal configuration error.
     */
    public static XrcEngine create(Kernel kernel) {
        XrcSpec spec = kernel.getConfig().getXrcSpec();
        if (spec == null || !spec.isXrcEnabled()) {
            log.info("XRC smart contracts are disabled");
            return null;
        }
        if (kernel.getDbFactory() == null || kernel.getAddressStore() == null || kernel.getBlockStore() == null) {
            // Running without contract execution while peers execute would silently diverge the
            // contract state, so a node that has XRC enabled must fail to start instead.
            throw new IllegalStateException("XRC is enabled but the storage layer is not initialised");
        }
        try {
            XrcEngine engine = new XrcEngine(kernel);
            log.info("XRC engine initialised: chainId={}, activationHeight={}, evm={}, stateDigest={}",
                    engine.chainId, spec.getXrcActivationHeight(), EVM_VERSION,
                    org.bouncycastle.util.encoders.Hex.toHexString(engine.getStateDigest().toArray()));
            return engine;
        } catch (Throwable t) {
            throw new IllegalStateException("XRC is enabled but the contract engine failed to initialise", t);
        }
    }

    // ------------------------------------------------------------------
    // activation
    // ------------------------------------------------------------------

    public boolean isEnabled() {
        return xrcSpec != null && xrcSpec.isXrcEnabled();
    }

    public long getActivationHeight() {
        return xrcSpec == null ? -1 : xrcSpec.getXrcActivationHeight();
    }

    public int getChainId() {
        return chainId;
    }

    public long getMaxGasLimit() {
        return maxGasLimit;
    }

    public int getMaxPayloadChunks() {
        return maxPayloadChunks;
    }

    /**
     * Whether contract execution is active at the given main chain height.
     */
    public boolean isActivated(long mainHeight) {
        if (!isEnabled()) {
            return false;
        }
        long activation = xrcSpec.getXrcActivationHeight();
        if (activation < 0 || mainHeight < activation) {
            return false;
        }
        long abort = xrcSpec.getXrcAbortHeight();
        return abort < 0 || mainHeight <= abort;
    }

    // ------------------------------------------------------------------
    // execution
    // ------------------------------------------------------------------

    /**
     * Executes the contract operation committed by {@code txBlock}.
     *
     * @param txBlock   the transaction block being applied by the main chain
     * @param mainBlock the main block that references (transitively) the transaction
     * @return the execution result, or {@code null} when the block is not an XRC transaction or
     *         XRC is not active at that height
     */
    public XrcExecutionResult apply(Block txBlock, Block mainBlock) {
        if (!isActivated(mainBlock.getInfo().getHeight())) {
            return null;
        }
        byte[] remarkBytes = txBlock.getInfo() == null ? null : txBlock.getInfo().getRemark();
        XrcRemark remark = XrcRemark.parse(remarkBytes);
        if (remark == null) {
            return null;
        }
        try {
            return execute(txBlock, mainBlock, remark);
        } catch (Throwable t) {
            log.error("XRC execution failed for tx {}", txBlock.getHashLow().toHexString(), t);
            return XrcExecutionResult.failed("internal error: " + t.getMessage(), null);
        }
    }

    private XrcExecutionResult execute(Block txBlock, Block mainBlock, XrcRemark remark) {
        byte[] txHash = txBlock.getHashLow().toArray();
        byte[] blockHash = mainBlock.getHashLow().toArray();
        long height = mainBlock.getInfo().getHeight();

        Bytes sender20;
        long txNonce;
        try {
            List<Address> inputs = txBlock.getInputs();
            if (inputs == null || inputs.size() != 1 || txBlock.getTxNonceField() == null) {
                return failEarly(txHash, blockHash, height, remark, new byte[20],
                        "XRC transaction must have exactly one account input and a nonce");
            }
            sender20 = BasicUtils.hash2byte(inputs.get(0).getAddress());
            txNonce = txBlock.getTxNonceField().getTransactionNonce().toLong();
        } catch (Throwable t) {
            return failEarly(txHash, blockHash, height, remark, new byte[20], "malformed transaction: " + t.getMessage());
        }

        XrcEnvelope envelope;
        try {
            if (remark.getChunkCount() <= 0 || remark.getChunkCount() > PROTOCOL_MAX_PAYLOAD_CHUNKS) {
                throw new XrcValidationException("invalid payload chunk count: " + remark.getChunkCount());
            }
            byte[] payload = XrcPayload.reassemble(txBlock, hash -> lookupRawBlock(hash), remark);
            envelope = XrcEnvelope.decode(payload);
            if (envelope.getOp() != remark.getOp()) {
                throw new XrcValidationException("remark operation does not match envelope");
            }
            if (!remark.matches(envelope.getHash())) {
                throw new XrcValidationException("envelope hash does not match the remark commitment");
            }
            envelope.validate(chainId, PROTOCOL_MAX_GAS_LIMIT);
            envelope.validateAgainst(txNonce, sender20);
        } catch (Throwable t) {
            return failEarly(txHash, blockHash, height, remark, sender20.toArray(), t.getMessage());
        }

        return runEnvelope(envelope, txHash, blockHash, height, mainBlock, true);
    }

    /**
     * Executes an envelope with the current state. When {@code persist} is {@code false} the call
     * is read-only (RPC {@code xdag_callContract}).
     */
    private XrcExecutionResult runEnvelope(XrcEnvelope envelope, byte[] txHash, byte[] blockHash, long height,
                                           Block mainBlock, boolean persist) {
        Bytes coinbase20 = coinbase(mainBlock);
        XrcBlockEnv blockEnv = new XrcBlockEnv(mainBlock, coinbase20, PROTOCOL_MAX_GAS_LIMIT);
        XrcBlockEnv.XrcBlockStore blockStoreAdapter =
                new XrcBlockEnv.XrcBlockStore(number -> blockHashByNumber(number));
        XrcRepository repository = new XrcRepository(contractStore, ledger, envelope.getSender(), envelope.getNonce());

        TransactionExecutor executor = new TransactionExecutor(new XrcTransaction(envelope), blockEnv, repository,
                blockStoreAdapter, evmSpec, new ProgramInvokeFactoryImpl(), 0);

        TransactionReceipt evmReceipt;
        try {
            evmReceipt = executor.run();
        } catch (Throwable t) {
            log.warn("XRC transaction {} failed: {}", Bytes32.wrap(txHash).toHexString(), t.toString());
            return failLate(envelope, txHash, blockHash, height, persist, "execution error: " + t.getMessage());
        }
        if (evmReceipt == null) {
            return failLate(envelope, txHash, blockHash, height, persist,
                    "rejected: insufficient balance, gas below intrinsic cost, or nonce mismatch");
        }

        boolean success = evmReceipt.isSuccess();
        Bytes contract = envelope.getOp() == XrcOp.CREATE
                ? Bytes.wrap(HashUtils.calcNewAddress(envelope.getSender().toArray(), envelope.getNonce()))
                : envelope.getTo();
        String error = "";
        if (!success) {
            error = evmReceipt.getReturnData().isEmpty() && evmReceipt.getLogs().isEmpty()
                    ? "execution reverted"
                    : "execution failed";
        }
        List<XrcLog> logs = XrcExecutionResult.toXrcLogs(evmReceipt.getLogs());
        XrcReceipt receipt = new XrcReceipt(txHash, blockHash, height,
                envelope.getSender().toArray(), contract.toArray(), envelope.getOp(), success,
                evmReceipt.getGasUsed(), envelope.getValue(), evmReceipt.getReturnData(), logs, error);

        if (persist) {
            if (success) {
                try {
                    persistTransaction(txHash, blockHash, height, repository, envelope, logs, receipt);
                } catch (Throwable t) {
                    log.error("Failed to persist XRC state for tx {}", Bytes32.wrap(txHash).toHexString(), t);
                    // the in-memory journal has already been reverted by persistTransaction on failure
                    storeReceipt(receipt);
                    return new XrcExecutionResult(false, evmReceipt.getGasUsed(), evmReceipt.getReturnData(),
                            contract, "state commit failed: " + t.getMessage(), receipt);
                }
            } else {
                storeReceipt(receipt);
            }
        }
        return new XrcExecutionResult(success, evmReceipt.getGasUsed(), evmReceipt.getReturnData(), contract,
                error, receipt);
    }

    private XrcExecutionResult failEarly(byte[] txHash, byte[] blockHash, long height, XrcRemark remark,
                                         byte[] sender20, String error) {
        Bytes contract = remark.getOp() == XrcOp.CREATE ? Bytes.EMPTY
                : Bytes.wrap(new byte[20]);
        XrcReceipt receipt = new XrcReceipt(txHash, blockHash, height, sender20, contract.toArray(),
                remark.getOp(), false, 0, 0, Bytes.EMPTY, new ArrayList<>(), error);
        storeReceipt(receipt);
        return new XrcExecutionResult(false, 0, Bytes.EMPTY, contract, error, receipt);
    }

    private XrcExecutionResult failLate(XrcEnvelope envelope, byte[] txHash, byte[] blockHash, long height,
                                        boolean persist, String error) {
        Bytes contract = envelope.getOp() == XrcOp.CREATE
                ? Bytes.wrap(HashUtils.calcNewAddress(envelope.getSender().toArray(), envelope.getNonce()))
                : envelope.getTo();
        XrcReceipt receipt = new XrcReceipt(txHash, blockHash, height, envelope.getSender().toArray(),
                contract.toArray(), envelope.getOp(), false, 0, envelope.getValue(), Bytes.EMPTY,
                new ArrayList<>(), error);
        if (persist) {
            storeReceipt(receipt);
        }
        return new XrcExecutionResult(false, 0, Bytes.EMPTY, contract, error, receipt);
    }

    private Block lookupRawBlock(Bytes32 hash) {
        Blockchain blockchain = kernel.getBlockchain();
        if (blockchain != null) {
            return blockchain.getBlockByHash(hash, true);
        }
        if (blockStore == null) {
            return null;
        }
        Block block = blockStore.getBlockByHash(hash, true);
        return block;
    }

    private Bytes32 blockHashByNumber(long number) {
        try {
            Blockchain blockchain = kernel.getBlockchain();
            if (blockchain == null || number < 0) {
                return null;
            }
            Block block = blockchain.getBlockByHeight(number);
            return block == null ? null : block.getHashLow();
        } catch (Throwable t) {
            return null;
        }
    }

    private Bytes coinbase(Block mainBlock) {
        Address coinbase = mainBlock.getCoinBase();
        if (coinbase == null) {
            return Bytes.wrap(new byte[20]);
        }
        return BasicUtils.hash2byte(coinbase.getAddress());
    }

    // ------------------------------------------------------------------
    // persistence
    // ------------------------------------------------------------------

    private void persistTransaction(byte[] txHash, byte[] blockHash, long height, XrcRepository repository,
                                    XrcEnvelope envelope, List<XrcLog> logs, XrcReceipt receipt) {
        Map<byte[], byte[]> puts = new LinkedHashMap<>();
        List<byte[]> deletes = new ArrayList<>();
        List<XrcJournal.Entry> journal = new ArrayList<>();

        Set<Bytes> deletedAccounts = repository.getDeletedAccounts();

        // 1. contract accounts
        for (Map.Entry<Bytes, XrcAccount> entry : repository.getAccounts().entrySet()) {
            Bytes address = entry.getKey();
            XrcAccount account = entry.getValue();
            boolean remove = account == null || deletedAccounts.contains(address);
            byte[] accountKey = XrcContractStore.accountKey(address);
            byte[] oldAccount = contractStore.get(accountKey);
            if (remove) {
                if (oldAccount != null) {
                    journal.add(XrcJournal.Entry.state(accountKey, oldAccount));
                    deletes.add(accountKey);
                }
                // purge every persisted storage slot of the account
                for (org.apache.commons.lang3.tuple.Pair<byte[], byte[]> row
                        : contractStore.prefix(XrcContractStore.storagePrefix(address))) {
                    journal.add(XrcJournal.Entry.state(row.getKey(), row.getValue()));
                    deletes.add(row.getKey());
                }
            } else {
                byte[] newAccount = account.serialize();
                if (!Arrays.equals(oldAccount, newAccount)) {
                    journal.add(XrcJournal.Entry.state(accountKey, oldAccount));
                    puts.put(accountKey, newAccount);
                }
            }
        }

        // 2. storage slots
        for (Map.Entry<Bytes, DataWord> entry : repository.getStorage().entrySet()) {
            byte[] key = entry.getKey().toArray();
            byte[] value = entry.getValue() == null ? null : entry.getValue().getData().toArray();
            byte[] old = contractStore.get(key);
            if (value == null) {
                if (old != null) {
                    journal.add(XrcJournal.Entry.state(key, old));
                    deletes.add(key);
                }
            } else if (!Arrays.equals(old, value)) {
                journal.add(XrcJournal.Entry.state(key, old));
                puts.put(key, value);
            }
        }

        // 3. balances
        Map<Bytes, BigInteger> balanceUpdates = new LinkedHashMap<>();
        for (Map.Entry<Bytes, BigInteger> entry : repository.getBalanceDeltas().entrySet()) {
            BigInteger delta = entry.getValue();
            if (delta.signum() == 0) {
                continue;
            }
            Bytes address = entry.getKey();
            BigInteger oldBalance = ledger.getBalance(address);
            BigInteger newBalance = oldBalance.add(delta);
            if (newBalance.signum() < 0 || newBalance.compareTo(XrcLedger.MAX_BALANCE) > 0) {
                throw new IllegalStateException("invalid resulting balance for " + address.toHexString());
            }
            byte[] oldRaw = addressStore.getBalanceRaw(address.toArray()) == null
                    ? null
                    : addressStore.getBalanceRaw(address.toArray()).toBytes().toArray();
            journal.add(XrcJournal.Entry.balance(address.toArray(), oldRaw));
            balanceUpdates.put(address, newBalance);
        }

        byte[] oldDigest = getStateDigest().toArray();
        if (journal.isEmpty()) {
            // nothing changed (for example a read-only call); only record the receipt
            storeReceipt(receipt);
            return;
        }
        byte[] newDigest = computeDigest(oldDigest, txHash, puts, deletes);
        XrcJournal journalRecord = new XrcJournal(txHash, blockHash, height, oldDigest, newDigest, journal);
        // 1. write the undo journal first; a crash from here on is recoverable from the pre-images
        contractStore.put(XrcContractStore.journalKey(Bytes.wrap(txHash)), journalRecord.serialize());

        // 2. apply ledger balance deltas. They live in the ADDRESS database and are therefore not
        // part of the contract-state WriteBatch below; the recovery scan reverts them through the
        // journal when the state batch was not committed.
        try {
            balanceUpdates.forEach((address, balance) -> ledger.setBalance(address, balance));

            // 3. commit contract state, digest, height, last-journal marker and receipt together
            puts.put(XrcContractStore.metaKey(XrcContractStore.META_STATE_DIGEST), newDigest);
            puts.put(XrcContractStore.metaKey(XrcContractStore.META_LAST_HEIGHT), longToBytes(height));
            puts.put(XrcContractStore.metaKey(XrcContractStore.META_LAST_JOURNAL), txHash);
            puts.put(XrcContractStore.receiptKey(Bytes.wrap(txHash)), receipt.serialize());
            contractStore.writeBatch(puts, deletes);
        } catch (Throwable t) {
            log.error("XRC state write failed, rolling back transaction", t);
            applyUndo(journalRecord);
            contractStore.delete(XrcContractStore.journalKey(Bytes.wrap(txHash)));
            contractStore.delete(XrcContractStore.metaKey(XrcContractStore.META_LAST_JOURNAL));
            throw t;
        }
    }

    private void storeReceipt(XrcReceipt receipt) {
        contractStore.put(XrcContractStore.receiptKey(Bytes.wrap(receipt.getTxHash())), receipt.serialize());
    }

    /**
     * Reverts the contract state changes of a transaction. Safe to call for transactions that were
     * never executed (pre-activation or failed formatting); in that case only a stale receipt is
     * removed.
     */
    public void revert(Block txBlock) {
        if (contractStore == null) {
            return;
        }
        try {
            revertInternal(txBlock);
        } catch (Throwable t) {
            log.error("Failed to revert XRC transaction {}; the node state may be inconsistent",
                    txBlock.getHashLow().toHexString(), t);
        }
    }

    private void revertInternal(Block txBlock) {
        byte[] txHash = txBlock.getHashLow().toArray();
        byte[] journalBytes = contractStore.get(XrcContractStore.journalKey(Bytes.wrap(txHash)));
        if (journalBytes != null) {
            XrcJournal journal = XrcJournal.deserialize(journalBytes);
            applyUndo(journal);
            contractStore.delete(XrcContractStore.journalKey(Bytes.wrap(txHash)));
            byte[] lastJournal = contractStore.getMeta(XrcContractStore.META_LAST_JOURNAL);
            if (lastJournal != null && Arrays.equals(lastJournal, txHash)) {
                contractStore.delete(XrcContractStore.metaKey(XrcContractStore.META_LAST_JOURNAL));
            }
            log.debug("Reverted XRC transaction {} at height {}", Bytes32.wrap(txHash).toHexString(),
                    journal.getMainHeight());
        }
        contractStore.delete(XrcContractStore.receiptKey(Bytes.wrap(txHash)));
    }

    private void applyUndo(XrcJournal journal) {
        Map<byte[], byte[]> puts = new LinkedHashMap<>();
        List<byte[]> deletes = new ArrayList<>();
        List<XrcJournal.Entry> balances = new ArrayList<>();
        List<XrcJournal.Entry> states = new ArrayList<>();
        for (XrcJournal.Entry entry : journal.getEntries()) {
            if (entry.type == XrcJournal.ENTRY_BALANCE) {
                balances.add(entry);
            } else {
                states.add(entry);
            }
        }
        for (XrcJournal.Entry entry : states) {
            if (entry.hadOldValue) {
                puts.put(entry.key, entry.oldValue);
            } else {
                deletes.add(entry.key);
            }
        }
        contractStore.writeBatch(puts, deletes);
        for (XrcJournal.Entry entry : balances) {
            if (entry.hadOldValue) {
                ledger.setBalance(Bytes.wrap(entry.key), new BigInteger(1, entry.oldValue));
            } else {
                ledger.setBalance(Bytes.wrap(entry.key), BigInteger.ZERO);
            }
        }
        contractStore.putMeta(XrcContractStore.META_STATE_DIGEST, journal.getOldDigest());
    }

    /**
     * Removes journals that were written but never applied (crash between journal write and state
     * write) and keeps journals that are still needed for re-organization.
     */
    public void recoverPendingJournals() {
        try {
            byte[] digest = contractStore.getMeta(XrcContractStore.META_STATE_DIGEST);
            byte[] lastJournal = contractStore.getMeta(XrcContractStore.META_LAST_JOURNAL);
            List<org.apache.commons.lang3.tuple.Pair<byte[], byte[]>> journals =
                    contractStore.prefix(new byte[] {XrcConstants.STATE_JOURNAL});
            for (org.apache.commons.lang3.tuple.Pair<byte[], byte[]> row : journals) {
                XrcJournal journal = XrcJournal.deserialize(row.getValue());
                if (journal == null) {
                    contractStore.delete(row.getKey());
                    continue;
                }
                if (lastJournal != null && Arrays.equals(lastJournal, journal.getTxHash())) {
                    // the state batch (including the last-journal marker) was committed
                    continue;
                }
                if (digest != null && Arrays.equals(journal.getNewDigest(), digest)) {
                    // committed, only the marker was lost
                    contractStore.putMeta(XrcContractStore.META_LAST_JOURNAL, journal.getTxHash());
                    continue;
                }
                if (digest == null || Arrays.equals(journal.getOldDigest(), digest)) {
                    // the state batch was never committed: roll the (possibly partially written)
                    // balances back to the pre-images and drop the journal
                    log.warn("Rolling back uncommitted XRC journal {}",
                            Bytes32.wrap(journal.getTxHash()).toHexString());
                    applyUndo(journal);
                    contractStore.delete(row.getKey());
                    continue;
                }
                // historical journal, still required for a future re-organization
            }
        } catch (Throwable t) {
            log.error("Failed to recover pending XRC journals", t);
        }
    }

    // ------------------------------------------------------------------
    // state digest
    // ------------------------------------------------------------------

    public Bytes32 getStateDigest() {
        byte[] digest = contractStore.getMeta(XrcContractStore.META_STATE_DIGEST);
        return digest == null ? Bytes32.wrap(emptyDigest) : Bytes32.wrap(digest);
    }

    public long getLastAppliedHeight() {
        byte[] raw = contractStore.getMeta(XrcContractStore.META_LAST_HEIGHT);
        if (raw == null || raw.length == 0) {
            return -1;
        }
        return Bytes.wrap(raw).toLong();
    }

    private static byte[] computeDigest(byte[] previous, byte[] txHash, Map<byte[], byte[]> puts,
                                        Collection<byte[]> deletes) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.writeBytes(previous);
        out.writeBytes(txHash);
        List<byte[]> keys = new ArrayList<>();
        keys.addAll(puts.keySet());
        keys.addAll(deletes);
        keys.sort(UNSIGNED_COMPARATOR);
        for (byte[] key : keys) {
            byte[] value = puts.get(key);
            out.writeBytes(intToBytes(key.length));
            out.writeBytes(key);
            if (value == null) {
                out.writeBytes(intToBytes(-1));
            } else {
                out.writeBytes(intToBytes(value.length));
                out.writeBytes(value);
            }
        }
        return io.xdag.crypto.hash.HashUtils.sha256(Bytes.wrap(out.toByteArray())).toArray();
    }

    private static final Comparator<byte[]> UNSIGNED_COMPARATOR = (a, b) -> {
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int cmp = Integer.compare(a[i] & 0xff, b[i] & 0xff);
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(a.length, b.length);
    };

    private static byte[] intToBytes(int value) {
        return new byte[] {(byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value};
    }

    private static byte[] longToBytes(long value) {
        byte[] out = new byte[8];
        for (int i = 7; i >= 0; i--) {
            out[i] = (byte) value;
            value >>>= 8;
        }
        return out;
    }

    // ------------------------------------------------------------------
    // read-only queries
    // ------------------------------------------------------------------

    public XrcReceipt getReceipt(Bytes32 txHash) {
        return XrcReceipt.deserialize(contractStore.get(XrcContractStore.receiptKey(txHash)));
    }

    public XrcAccount getAccount(Bytes address20) {
        return contractStore.getAccount(address20);
    }

    public Bytes getCode(Bytes address20) {
        XrcAccount account = contractStore.getAccount(address20);
        return account == null ? Bytes.EMPTY : account.getCodeBytes();
    }

    public DataWord getStorage(Bytes address20, Bytes32 slot) {
        byte[] raw = contractStore.get(XrcContractStore.storageKey(address20, slot));
        return raw == null ? null : DataWord.of(Bytes.wrap(raw));
    }

    /**
     * Read-only contract call (`eth_call` equivalent). No state is persisted.
     */
    public XrcExecutionResult call(Bytes from20, Bytes to20, Bytes data, long gas, long value, boolean create) {
        Block head = currentHead();
        if (head == null) {
            return XrcExecutionResult.failed("no main block available", null);
        }
        Bytes sender = from20 == null ? Bytes.wrap(new byte[20]) : from20;
        if (sender.size() != 20) {
            return XrcExecutionResult.failed("sender must be 20 bytes", null);
        }
        long nonce = Math.max(1, ledger.getNonce(sender) + 1);
        long gasLimit = Math.max(XrcConstants.MIN_GAS_LIMIT,
                Math.min(gas <= 0 ? PROTOCOL_MAX_GAS_LIMIT : gas, PROTOCOL_MAX_GAS_LIMIT));
        XrcEnvelope envelope;
        try {
            envelope = create
                    ? XrcEnvelope.create(XrcOp.CREATE, chainId, nonce, gasLimit, value, sender, Bytes.EMPTY, data)
                    : XrcEnvelope.create(XrcOp.CALL, chainId, nonce, gasLimit, value, sender, to20, data);
            envelope.validate(chainId, PROTOCOL_MAX_GAS_LIMIT);
        } catch (Throwable t) {
            return XrcExecutionResult.failed(t.getMessage(), null);
        }
        return runEnvelope(envelope, new byte[32], head.getHashLow().toArray(), head.getInfo().getHeight(), head, false);
    }

    private Block currentHead() {
        Blockchain blockchain = kernel.getBlockchain();
        if (blockchain == null) {
            return null;
        }
        long height = blockchain.getLatestMainBlockNumber();
        Block main = blockchain.getBlockByHeight(height);
        if (main != null) {
            return main;
        }
        List<Block> blocks = blockchain.listMainBlocks(1);
        return blocks == null || blocks.isEmpty() ? null : blocks.get(0);
    }

    /** Exact native-unit string used by RPC responses. */
    public static String formatNative(BigInteger value) {
        return value.toString();
    }

    /** Parses a native-unit amount. */
    public static BigInteger parseNative(String value) {
        if (value == null || value.isBlank()) {
            return BigInteger.ZERO;
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("0x") || trimmed.startsWith("0X")) {
            return new BigInteger(trimmed.substring(2), 16);
        }
        return new BigInteger(trimmed);
    }

    public Map<String, Object> getStatus() {
        Map<String, Object> status = new HashMap<>();
        status.put("enabled", isEnabled());
        status.put("activationHeight", getActivationHeight());
        status.put("chainId", chainId);
        status.put("evmVersion", EVM_VERSION);
        status.put("maxGasLimit", maxGasLimit);
        status.put("maxPayloadChunks", maxPayloadChunks);
        status.put("protocolMaxGasLimit", PROTOCOL_MAX_GAS_LIMIT);
        status.put("protocolMaxPayloadChunks", PROTOCOL_MAX_PAYLOAD_CHUNKS);
        status.put("maxPayloadBytes", maxPayloadChunks * XrcConstants.CHUNK_BYTES);
        status.put("lastAppliedHeight", getLastAppliedHeight());
        status.put("stateDigest", getStateDigest().toHexString());
        status.put("nativeUnitsPerXdag", "4294967296");
        return status;
    }

    /** Exposes the store for tests and tooling. */
    public XrcContractStore getContractStore() {
        return contractStore;
    }

    public XrcLedger getLedger() {
        return ledger;
    }

}
