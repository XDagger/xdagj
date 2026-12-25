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
import io.xdag.core.XAmount;
import io.xdag.db.AddressStore;
import io.xdag.db.SnapshotManifest;
import io.xdag.db.rocksdb.DatabaseName;
import io.xdag.db.rocksdb.KVSource;
import io.xdag.db.rocksdb.RocksdbKVSource;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The XRC smart contract engine.
 *
 * <p>It is the only component that mutates contract state. It is invoked from
 * {@code BlockchainImpl#applyBlock} when a previously orphan transaction block becomes part of
 * the applied main chain, and from {@code BlockchainImpl#unApplyBlock} when a re-organization
 * removes that transaction again.</p>
 *
 * <p>Execution is deterministic: the EVM specification is pinned ({@link XrcGasSpec}), balances
 * are integers in the native ledger unit, timestamps come from the enclosing main block, and no
 * wall-clock or host specific value is observable by contract code.</p>
 *
 * <p>The gas market is deterministic as well. The base fee is fixed for a main block, adjusted
 * from the aggregate gas used by that block and floored at {@link XrcConstants#MIN_BASE_FEE}. A
 * transaction must bid at least the base fee and may consume at most its gas limit. The base-fee
 * part of the fee is burned; only the tip is paid from the sender to the main block coinbase.</p>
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
    private final XrcPayloadLifecycle payloadLifecycle;
    private final XrcGasMarket gasMarket;
    private final XrcGasSpec evmSpec = new XrcGasSpec();

    private final int chainId;
    /** Local wallet/API policy; not used for consensus validation. */
    private final long maxGasLimit;
    private final int maxPayloadChunks;
    /** Protocol caps: fixed constants so that a misconfigured node cannot diverge. */
    private static final long PROTOCOL_MAX_GAS_LIMIT = XrcConstants.DEFAULT_MAX_GAS_LIMIT;
    private static final long PROTOCOL_BLOCK_GAS_LIMIT = XrcConstants.BLOCK_GAS_LIMIT;
    private static final int PROTOCOL_MAX_PAYLOAD_CHUNKS = XrcConstants.MAX_PAYLOAD_CHUNKS;

    private final byte[] emptyDigest = new byte[32];
    /** Limit concurrent unauthenticated read-only executions (eth_call style). */
    private final java.util.concurrent.Semaphore readOnlySlots = new java.util.concurrent.Semaphore(2);
    /** Set when an internal failure makes the local contract state unsafe to extend. */
    private volatile boolean stateCorrupted;
    /** Structural validation cache; payload blocks and transaction bytes are immutable. */
    private final Map<Bytes32, TxValidation> validationCache = new ConcurrentHashMap<>();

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
        SnapshotManifest snapshot = prepareSnapshotState(kernel);
        KVSource<byte[], byte[]> db = kernel.getDbFactory().getDB(DatabaseName.CONTRACT);
        this.contractStore = new XrcContractStore(db);
        this.contractStore.init();
        this.ledger = new XrcLedger(addressStore);
        this.payloadLifecycle = new XrcPayloadLifecycle(contractStore);
        this.gasMarket = new XrcGasMarket(contractStore, getActivationHeight());
        long recoveredGasHeight = this.gasMarket.initialize();
        if (recoveredGasHeight > 0) {
            appendGasDigest(recoveredGasHeight);
            contractStore.putMeta(XrcContractStore.META_LAST_HEIGHT, longToBytes(recoveredGasHeight));
        } else {
            long lastGasHeight = this.gasMarket.lastBlockHeight();
            if (lastGasHeight > 0 && this.gasMarket.hasGasUsed(lastGasHeight)) {
                // A crash after commitBlock but before the digest append leaves a committed gas
                // record without its digest entry.
                appendGasDigest(lastGasHeight);
            }
        }
        recoverPendingJournals();
        validateSnapshotState(snapshot);
        validateSnapshotCompatibility();
        if (stateCorrupted || contractStore.getMeta(XrcContractStore.META_STATE_CORRUPTED) != null) {
            stateCorrupted = true;
            throw new IllegalStateException(
                    "contract state is marked corrupted; resync from a clean snapshot is required");
        }
    }

    /**
     * Persists the fail-stop marker before any further state can be advanced. A restart sees the
     * marker and refuses to start instead of extending an unknown state.
     */
    private void markCorrupted(String reason, Throwable error) {
        stateCorrupted = true;
        try {
            contractStore.putMeta(XrcContractStore.META_STATE_CORRUPTED,
                    reason.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Throwable markerFailure) {
            log.error("Failed to persist the XRC corruption marker", markerFailure);
        }
        if (error == null) {
            log.error("{}; contract state requires a resync", reason);
        } else {
            log.error("{}{}; contract state requires a resync", reason,
                    error.getMessage() == null ? "" : ": " + error.getMessage(), error);
        }
    }

    /**
     * Installs the contract database of an installed snapshot on the first boot after the
     * snapshot was placed under the store directory. Must run before the CONTRACT database is
     * opened by the engine.
     *
     * @return the installed snapshot manifest, or {@code null} when no snapshot is installed
     */
    private SnapshotManifest prepareSnapshotState(Kernel kernel) {
        if (kernel.getConfig().getSnapshotSpec() == null
                || !kernel.getConfig().getSnapshotSpec().isSnapshotEnabled()) {
            // A node that does not boot from a snapshot ignores any leftover snapshot directory.
            return null;
        }
        String storeDir = kernel.getConfig().getNodeSpec().getStoreDir();
        SnapshotManifest snapshot = SnapshotManifest.load(storeDir);
        if (snapshot == null) {
            return null;
        }
        snapshot.requireMatches(kernel.getConfig().getSnapshotSpec(),
                kernel.getConfig().getNetwork(), chainId);
        validateSnapshotDigest(snapshot);
        boolean pendingBoot = kernel.getBlockStore() == null || !kernel.getBlockStore().isSnapshotBoot();
        if (pendingBoot) {
            long activation = getActivationHeight();
            if (activation >= 0 && snapshot.getHeight() >= activation) {
                SnapshotManifest.installContractDatabase(storeDir);
            } else {
                // XRC was not active at the snapshot height, so no contract state may exist yet.
                try {
                    SnapshotManifest.deleteRecursively(
                            java.nio.file.Paths.get(storeDir, DatabaseName.CONTRACT.toString()));
                } catch (java.io.IOException e) {
                    throw new IllegalStateException("failed to reset the CONTRACT database before the"
                            + " snapshot boot", e);
                }
            }
        }
        return snapshot;
    }

    /**
     * Verifies that the manifest digest matches the CONTRACT database that was shipped in the
     * snapshot itself. The live database may have advanced past the snapshot height, so comparing
     * the manifest with the live digest would wrongly reject a healthy node after a restart.
     */
    private void validateSnapshotDigest(SnapshotManifest snapshot) {
        String expectedDigest = snapshot.getStateDigest();
        if (expectedDigest == null) {
            return;
        }
        String storeDir = kernel.getConfig().getNodeSpec().getStoreDir();
        Path contractDir = SnapshotManifest.directory(storeDir)
                .resolve(DatabaseName.CONTRACT.toString());
        if (!Files.isDirectory(contractDir)) {
            throw new IllegalStateException("snapshot CONTRACT state digest is recorded in the"
                    + " manifest but the snapshot CONTRACT database is missing; the snapshot is"
                    + " stale or partial");
        }
        RocksdbKVSource source = new RocksdbKVSource("SNAPSHOT/CONTRACT");
        source.setConfig(kernel.getConfig());
        source.init();
        try {
            byte[] digest = new XrcContractStore(source)
                    .getMeta(XrcContractStore.META_STATE_DIGEST);
            if (digest == null) {
                throw new IllegalStateException("snapshot CONTRACT database has no state digest"
                        + " but the manifest records " + expectedDigest
                        + "; the snapshot is stale or partial");
            }
            String actualDigest = org.bouncycastle.util.encoders.Hex.toHexString(digest);
            if (!expectedDigest.equalsIgnoreCase(actualDigest)) {
                throw new IllegalStateException("snapshot CONTRACT state digest mismatch: manifest"
                        + " records " + expectedDigest + " but the snapshot database is at "
                        + actualDigest + "; the snapshot is stale or partial");
            }
        } finally {
            source.close();
        }
    }

    /**
     * Refuses to run with contract state that does not correspond to the snapshot height. A stale
     * or partially copied CONTRACT database would otherwise be extended silently.
     */
    private void validateSnapshotState(SnapshotManifest snapshot) {
        if (snapshot == null) {
            return;
        }
        long last = getLastAppliedHeight();
        long activation = getActivationHeight();
        boolean booted = kernel.getBlockStore() != null && kernel.getBlockStore().isSnapshotBoot();
        String expectedDigest = snapshot.getStateDigest();
        if (activation >= 0 && snapshot.getHeight() >= activation) {
            if (snapshot.getXrcLastAppliedHeight() != snapshot.getHeight()) {
                throw new IllegalStateException("snapshot CONTRACT state is at height "
                        + snapshot.getXrcLastAppliedHeight() + " but the snapshot is at height "
                        + snapshot.getHeight() + "; the snapshot is stale or partial");
            }
            if (!booted && last != snapshot.getHeight()) {
                throw new IllegalStateException("snapshot CONTRACT state is at height " + last
                        + " but the snapshot is at height " + snapshot.getHeight()
                        + "; refusing to start on stale or partial state");
            }
            if (booted && last < snapshot.getHeight()) {
                throw new IllegalStateException("contract state height " + last
                        + " is behind the snapshot height " + snapshot.getHeight()
                        + "; refusing to start with an inconsistent database");
            }
        } else if (!booted && last != -1) {
            throw new IllegalStateException("snapshot was taken before XRC activation but the"
                    + " CONTRACT database already contains state at height " + last);
        }
        if (expectedDigest == null) {
            return;
        }
        if (last == snapshot.getHeight()) {
            String actualDigest = org.bouncycastle.util.encoders.Hex.toHexString(
                    getStateDigest().toArray());
            if (!expectedDigest.equalsIgnoreCase(actualDigest)) {
                throw new IllegalStateException("snapshot CONTRACT state digest mismatch: manifest"
                        + " records " + expectedDigest + " but the installed database is at "
                        + actualDigest + "; the snapshot is stale or partial");
            }
        } else if (last > snapshot.getHeight()) {
            validateLiveDigestCheckpoint(last);
        } else {
            String actualDigest = org.bouncycastle.util.encoders.Hex.toHexString(
                    getStateDigest().toArray());
            if (!expectedDigest.equalsIgnoreCase(actualDigest)) {
                throw new IllegalStateException("snapshot CONTRACT state digest mismatch: manifest"
                        + " records " + expectedDigest + " but the installed database is at "
                        + actualDigest + "; the snapshot is stale or partial");
            }
        }
    }

    /**
     * Verifies the current live state against the per-height checkpoint written when the latest
     * main block finished. The snapshot digest belongs to the snapshot height, so an advanced
     * node is checked against its own live checkpoint instead.
     */
    private void validateLiveDigestCheckpoint(long height) {
        long activation = getActivationHeight();
        if (activation < 0 || height < activation) {
            return;
        }
        byte[] checkpoint = contractStore.get(XrcContractStore.metaKey(gasDigestKey(height)));
        if (checkpoint == null) {
            throw new IllegalStateException("live CONTRACT state checkpoint at height " + height
                    + " is missing; resync required");
        }
        byte[] expected = computeGasDigest(checkpoint, height, gasMarket.gasUsedAt(height),
                gasMarket.baseFeeAt(height), gasMarket.baseFeeAt(height + 1));
        byte[] actual = getStateDigest().toArray();
        if (!Arrays.equals(expected, actual)) {
            throw new IllegalStateException("live CONTRACT state digest mismatch at height "
                    + height + ": checkpoint records "
                    + org.bouncycastle.util.encoders.Hex.toHexString(expected)
                    + " but the live database is at "
                    + org.bouncycastle.util.encoders.Hex.toHexString(actual)
                    + "; the database is stale or corrupt");
        }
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
     * Creates the engine when XRC is enabled, otherwise returns {@code null}. A node that has
     * XRC enabled but cannot initialise the engine fails to start instead of silently diverging.
     */
    public static XrcEngine create(Kernel kernel) {
        XrcSpec spec = kernel.getConfig().getXrcSpec();
        if (spec == null || !spec.isXrcEnabled()) {
            log.info("XRC smart contracts are disabled");
            return null;
        }
        if (kernel.getDbFactory() == null || kernel.getAddressStore() == null || kernel.getBlockStore() == null) {
            throw new IllegalStateException("XRC is enabled but the storage layer is not initialised");
        }
        try {
            XrcEngine engine = new XrcEngine(kernel);
            log.info("XRC engine initialised: chainId={}, activationHeight={}, evm={}, baseFee={}, stateDigest={}",
                    engine.chainId, spec.getXrcActivationHeight(), EVM_VERSION, engine.getBaseFee(),
                    org.bouncycastle.util.encoders.Hex.toHexString(engine.getStateDigest().toArray()));
            return engine;
        } catch (Throwable t) {
            throw new IllegalStateException("XRC is enabled but the contract engine failed to initialise", t);
        }
    }

    // ------------------------------------------------------------------
    // activation and protocol parameters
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

    public long getBlockGasLimit() {
        return PROTOCOL_BLOCK_GAS_LIMIT;
    }

    public long getBlockGasTarget() {
        return XrcConstants.BLOCK_GAS_TARGET;
    }

    public long getBaseFee() {
        return gasMarket.currentBaseFee();
    }

    /**
     * Suggested bid for wallets: the current base fee plus a 12.5% margin, but at least 1.
     */
    public long getSuggestedGasPrice() {
        long baseFee = getBaseFee();
        long suggested = baseFee + baseFee / 8;
        if (baseFee > 0) {
            suggested = Math.max(suggested, baseFee + 1);
        }
        return Math.max(1L, Math.min(XrcConstants.MAX_GAS_PRICE, suggested));
    }

    public long getLastBlockGasUsed() {
        return gasMarket.lastBlockGasUsed();
    }

    public long getGasUsedAt(long height) {
        return gasMarket.gasUsedAt(height);
    }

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

    /** Result of the deterministic admission check of an XRC transaction block. */
    public enum TxValidationStatus {
        VALID,
        INCOMPLETE,
        INVALID
    }

    /**
     * Structural admission result. {@link TxValidationStatus#INCOMPLETE} means the transaction
     * is well formed but at least one payload block has not been received yet, so the caller
     * should request the missing block instead of charging the legacy fee or rejecting the
     * transaction.
     */
    public static final class TxValidation {
        private final TxValidationStatus status;
        private final String error;
        private final Bytes32 missingRef;
        private final long gasPrice;
        private final long gasLimit;
        private final Bytes sender;
        private final BigInteger value;
        private final long intrinsicGas;

        private TxValidation(TxValidationStatus status, String error, Bytes32 missingRef,
                             long gasPrice, long gasLimit, Bytes sender, BigInteger value,
                             long intrinsicGas) {
            this.status = status;
            this.error = error;
            this.missingRef = missingRef;
            this.gasPrice = gasPrice;
            this.gasLimit = gasLimit;
            this.sender = sender;
            this.value = value;
            this.intrinsicGas = intrinsicGas;
        }

        public static TxValidation valid(long gasPrice, long gasLimit, Bytes sender,
                                         BigInteger value, long intrinsicGas) {
            return new TxValidation(TxValidationStatus.VALID, "", null, gasPrice, gasLimit,
                    sender, value, intrinsicGas);
        }

        public static TxValidation incomplete(Bytes32 missingRef) {
            return new TxValidation(TxValidationStatus.INCOMPLETE,
                    "waiting for payload block " + missingRef.toHexString(), missingRef, 0, 0,
                    null, BigInteger.ZERO, 0);
        }

        public static TxValidation invalid(String error) {
            return new TxValidation(TxValidationStatus.INVALID, error, null, 0, 0,
                    null, BigInteger.ZERO, 0);
        }

        public boolean isValid() {
            return status == TxValidationStatus.VALID;
        }

        public boolean isIncomplete() {
            return status == TxValidationStatus.INCOMPLETE;
        }

        public TxValidationStatus getStatus() {
            return status;
        }

        public String getError() {
            return error;
        }

        public Bytes32 getMissingRef() {
            return missingRef;
        }

        public long getGasPrice() {
            return gasPrice;
        }

        public long getGasLimit() {
            return gasLimit;
        }
    }

    /**
     * Deterministically validates the envelope, payload chain, sender and nonce of a transaction
     * block without executing it. This is the admission predicate used by the main-chain
     * validator; an invalid XRC-marked transaction is rejected instead of being allowed to move
     * ledger value for free.
     */
    public TxValidation validateTransaction(Block txBlock) {
        return applyAdmissionCheck(validateTransactionStructure(txBlock));
    }

    /**
     * Stateful admission predicates: the sender must be able to pay for the value plus the
     * maximum gas cost. This is deliberately not cached because balances change over time.
     */
    private TxValidation applyAdmissionCheck(TxValidation validation) {
        if (!validation.isValid()) {
            return validation;
        }
        BigInteger maxGasCost = BigInteger.valueOf(validation.gasLimit)
                .multiply(BigInteger.valueOf(validation.gasPrice));
        BigInteger required = validation.value.add(maxGasCost);
        BigInteger balance = ledger.getBalance(validation.sender);
        if (balance.compareTo(required) < 0) {
            return TxValidation.invalid("insufficient balance: need " + required
                    + " native units, have " + balance);
        }
        return validation;
    }

    /**
     * Deterministic, cacheable structural validation of an XRC transaction.
     */
    private TxValidation validateTransactionStructure(Block txBlock) {
        if (!isEnabled() || txBlock == null || txBlock.getInfo() == null) {
            return TxValidation.invalid("XRC is not enabled");
        }
        XrcRemark remark = XrcRemark.parse(txBlock.getInfo().getRemark());
        if (remark == null) {
            return TxValidation.invalid("remark is not an XRC remark");
        }
        if (remark.getVersion() != XrcConstants.VERSION) {
            return TxValidation.invalid("unsupported XRC remark version: " + (remark.getVersion() & 0xff));
        }
        if (remark.getOp() == null) {
            return TxValidation.invalid("unknown XRC operation in remark");
        }
        Bytes32 cacheKey = txBlock.getHashLow();
        TxValidation cached = validationCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        try {
            List<Address> inputs = txBlock.getInputs();
            if (inputs == null || inputs.size() != 1 || txBlock.getTxNonceField() == null) {
                return cache(cacheKey, TxValidation.invalid(
                        "XRC transaction must have exactly one account input and a nonce"));
            }
            Bytes sender20 = BasicUtils.hash2byte(inputs.get(0).getAddress());
            long txNonce = txBlock.getTxNonceField().getTransactionNonce().toLong();
            if (remark.getChunkCount() <= 0 || remark.getChunkCount() > PROTOCOL_MAX_PAYLOAD_CHUNKS) {
                return cache(cacheKey, TxValidation.invalid(
                        "invalid payload chunk count: " + remark.getChunkCount()));
            }
            byte[] payload = XrcPayload.reassemble(txBlock, this::lookupRawBlock, remark);
            XrcEnvelope envelope = XrcEnvelope.decode(payload);
            if (envelope.getVersion() != remark.getVersion()) {
                return cache(cacheKey, TxValidation.invalid(
                        "remark and envelope versions differ"));
            }
            if (envelope.getOp() != remark.getOp()) {
                return cache(cacheKey, TxValidation.invalid(
                        "remark operation does not match envelope"));
            }
            if (!remark.matches(envelope.getHash())) {
                return cache(cacheKey, TxValidation.invalid(
                        "envelope hash does not match the remark commitment"));
            }
            envelope.validate(chainId, PROTOCOL_MAX_GAS_LIMIT);
            envelope.validateAgainst(txNonce, sender20);
            long intrinsic = XrcService.intrinsicGas(envelope, remark.getChunkCount());
            if (envelope.getGasLimit() < intrinsic) {
                return cache(cacheKey, TxValidation.invalid("gas limit " + envelope.getGasLimit()
                        + " is below the intrinsic cost " + intrinsic));
            }
            TxValidation valid = TxValidation.valid(envelope.getGasPrice(), envelope.getGasLimit(),
                    sender20, BigInteger.valueOf(envelope.getValue()), intrinsic);
            return cache(cacheKey, valid);
        } catch (XrcValidationException e) {
            if (e.getMissingRef() != null) {
                return TxValidation.incomplete(e.getMissingRef());
            }
            return cache(cacheKey, TxValidation.invalid(e.getMessage()));
        } catch (Throwable t) {
            return cache(cacheKey, TxValidation.invalid("malformed XRC transaction: " + t.getMessage()));
        }
    }

    private TxValidation cache(Bytes32 key, TxValidation validation) {
        if (validationCache.size() > 8192) {
            validationCache.clear();
        }
        validationCache.put(key, validation);
        return validation;
    }

    /**
     * Whether a block commits a fully validated XRC contract operation.
     */
    public boolean isXrcTransaction(Block block) {
        return validateTransactionStructure(block).isValid();
    }

    /**
     * Whether the block is a structurally recognizable XRC transaction (a valid envelope and
     * payload chain, or an incomplete chain waiting for payload blocks). Before activation this
     * distinguishes a genuine premature contract transaction from a legacy memo that merely
     * begins with the {@code XRC1} bytes.
     */
    public boolean isPrematureXrcTransaction(Block block) {
        TxValidation validation = validateTransactionStructure(block);
        return validation.isValid() || validation.isIncomplete();
    }

    // ------------------------------------------------------------------
    // main block gas accounting
    // ------------------------------------------------------------------

    /**
     * Creates the gas context of a main block before its transactions are applied.
     */
    public XrcBlockContext beginBlock(Block mainBlock) {
        long height = mainBlock.getInfo().getHeight();
        long previousHeight = gasMarket.lastBlockHeight();
        gasMarket.beginBlock(height);
        // A crash before beginBlock may have left empty heights without a gas digest.
        for (long h = Math.max(1L, previousHeight + 1); h < height; h++) {
            appendGasDigest(h);
        }
        return new XrcBlockContext(height, gasMarket.baseFeeAt(height), PROTOCOL_BLOCK_GAS_LIMIT,
                coinbase(mainBlock));
    }

    /**
     * Persists the aggregate gas usage of a main block and derives the base fee for the next one.
     */
    public void finishBlock(XrcBlockContext context) {
        if (context == null) {
            return;
        }
        long height = context.getHeight();
        long gasUsed = context.getGasUsed();
        long nextBaseFee = XrcGasMarket.nextBaseFee(context.getBaseFee(), gasUsed);
        gasMarket.commitBlock(context);
        contractStore.putMeta(XrcContractStore.META_LAST_HEIGHT, longToBytes(height));
        appendGasDigest(height);
        prune(height);
        payloadLifecycle.sweep(blockStore, height);
        log.debug("XRC block {} gasUsed={}, nextBaseFee={}", height, gasUsed, nextBaseFee);
    }

    /**
     * Discards the gas accounting of a main block that was not applied.
     */
    public void abortBlock(XrcBlockContext context) {
        if (context != null) {
            gasMarket.abortPending();
        }
    }

    /**
     * Restores the base fee of the parent block after a main-chain reorganization.
     */
    public void unwindBlock(Block mainBlock) {
        long height = mainBlock.getInfo().getHeight();
        if (isActivated(height)) {
            byte[] oldDigest = contractStore.get(XrcContractStore.metaKey(gasDigestKey(height)));
            if (oldDigest == null) {
                markCorrupted("missing gas digest for activated block at height " + height, null);
                throw new IllegalStateException("missing gas digest for height " + height
                        + "; resync required");
            }
            contractStore.putMeta(XrcContractStore.META_STATE_DIGEST, oldDigest);
            contractStore.delete(XrcContractStore.metaKey(gasDigestKey(height)));
            gasMarket.unwindBlock(height);
            contractStore.putMeta(XrcContractStore.META_LAST_HEIGHT, longToBytes(height - 1));
        }
    }

    /**
     * Binds the gas-market result of a finished block to the state digest and stores the previous
     * digest for an exact reorg restore. Idempotent, so crash recovery can call it again.
     */
    private void appendGasDigest(long height) {
        if (contractStore.get(XrcContractStore.metaKey(gasDigestKey(height))) != null) {
            return;
        }
        long gasUsed = gasMarket.gasUsedAt(height);
        long baseFee = gasMarket.baseFeeAt(height);
        long nextBaseFee = gasMarket.baseFeeAt(height + 1);
        byte[] oldDigest = getStateDigest().toArray();
        byte[] newDigest = computeGasDigest(oldDigest, height, gasUsed, baseFee, nextBaseFee);
        contractStore.put(XrcContractStore.metaKey(gasDigestKey(height)), oldDigest);
        contractStore.putMeta(XrcContractStore.META_STATE_DIGEST, newDigest);
    }

    private static byte[] computeGasDigest(byte[] oldDigest, long height, long gasUsed,
                                           long baseFee, long nextBaseFee) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.writeBytes(oldDigest);
        out.writeBytes("gas".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        out.writeBytes(longToBytes(height));
        out.writeBytes(longToBytes(gasUsed));
        out.writeBytes(longToBytes(baseFee));
        out.writeBytes(longToBytes(nextBaseFee));
        return io.xdag.crypto.hash.HashUtils.sha256(
                Bytes.wrap(out.toByteArray())).toArray();
    }

    private static byte[] gasDigestKey(long height) {
        return ("gasDigest/" + height).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------
    // execution
    // ------------------------------------------------------------------

    /**
     * Executes the contract operation committed by {@code txBlock}.
     *
     * @param txBlock   the transaction block being applied by the main chain
     * @param mainBlock the main block that references (transitively) the transaction
     * @param context   per-main-block gas context, {@code null} for read-only calls
     * @return the execution result, or {@code null} when the block is not an XRC transaction or
     *         XRC is not active at that height
     */
    public XrcExecutionResult apply(Block txBlock, Block mainBlock, XrcBlockContext context) {
        if (stateCorrupted) {
            return XrcExecutionResult.failed(
                    "contract state is inconsistent after an internal failure; resync required", null);
        }
        if (!isActivated(mainBlock.getInfo().getHeight())) {
            return null;
        }
        XrcRemark remark = XrcRemark.parse(txBlock.getInfo() == null ? null : txBlock.getInfo().getRemark());
        if (remark == null) {
            return null;
        }
        try {
            XrcExecutionResult result = execute(txBlock, mainBlock, remark, context);
            if (result != null) {
                // The transaction is part of a main block now, so its payload chain is permanent
                // chain data and must never be garbage collected.
                List<io.xdag.core.Address> refs = XrcPayload.collectPayloadRefs(txBlock);
                if (refs.size() == 1) {
                    payloadLifecycle.markApplied(refs.get(0).getAddress());
                }
            }
            return result;
        } catch (Throwable t) {
            markCorrupted("XRC execution failed for tx " + txBlock.getHashLow().toHexString(), t);
            return XrcExecutionResult.failed("internal error: " + t.getMessage(), null);
        }
    }

    private XrcExecutionResult execute(Block txBlock, Block mainBlock, XrcRemark remark,
                                       XrcBlockContext context) {
        byte[] txHash = txBlock.getHashLow().toArray();
        byte[] blockHash = mainBlock.getHashLow().toArray();
        long height = mainBlock.getInfo().getHeight();

        Bytes sender20;
        long txNonce;
        try {
            List<Address> inputs = txBlock.getInputs();
            if (inputs == null || inputs.size() != 1 || txBlock.getTxNonceField() == null) {
                throw new IllegalStateException(
                        "XRC transaction must have exactly one account input and a nonce");
            }
            sender20 = BasicUtils.hash2byte(inputs.get(0).getAddress());
            txNonce = txBlock.getTxNonceField().getTransactionNonce().toLong();
        } catch (Throwable t) {
            throw new IllegalStateException("malformed XRC transaction "
                    + txBlock.getHashLow().toHexString(), t);
        }

        XrcEnvelope envelope;
        try {
            if (remark.getChunkCount() <= 0 || remark.getChunkCount() > PROTOCOL_MAX_PAYLOAD_CHUNKS) {
                throw new XrcValidationException("invalid payload chunk count: " + remark.getChunkCount());
            }
            if (remark.getVersion() != XrcConstants.VERSION) {
                throw new XrcValidationException("unsupported XRC remark version: "
                        + (remark.getVersion() & 0xff));
            }
            byte[] payload = XrcPayload.reassemble(txBlock, this::lookupRawBlock, remark);
            envelope = XrcEnvelope.decode(payload);
            if (envelope.getVersion() != remark.getVersion()) {
                throw new XrcValidationException("remark and envelope versions differ");
            }
            if (envelope.getOp() != remark.getOp()) {
                throw new XrcValidationException("remark operation does not match envelope");
            }
            if (!remark.matches(envelope.getHash())) {
                throw new XrcValidationException("envelope hash does not match the remark commitment");
            }
            envelope.validate(chainId, PROTOCOL_MAX_GAS_LIMIT);
            envelope.validateAgainst(txNonce, sender20);
        } catch (XrcValidationException e) {
            // The transaction was admitted into the block store with a valid signed payload
            // commitment. Missing or changed payload data at apply time is a local integrity
            // failure; silently producing a failed receipt would diverge from nodes that have
            // the data, so stop instead of extending contract state.
            throw new IllegalStateException("XRC transaction " + txBlock.getHashLow().toHexString()
                    + " has missing or invalid payload data: " + e.getMessage(), e);
        } catch (Throwable t) {
            throw new IllegalStateException("malformed XRC transaction "
                    + txBlock.getHashLow().toHexString(), t);
        }

        if (context != null) {
            try {
                envelope.validateGasPrice(context.getBaseFee());
            } catch (XrcValidationException e) {
                return failLate(envelope, txHash, blockHash, height, true, e.getMessage());
            }
            if (!context.canFit(envelope.getGasLimit())) {
                return failLate(envelope, txHash, blockHash, height, true,
                        "block gas limit exceeded: used " + context.getGasUsed() + " of "
                                + context.getGasLimit());
            }
            if (!context.canFitPayload(envelope.getSender(), remark.getChunkCount())) {
                return failLate(envelope, txHash, blockHash, height, true,
                        "block payload limit exceeded: used " + context.getPayloadChunksUsed()
                                + " of " + XrcConstants.MAX_PAYLOAD_CHUNKS_PER_BLOCK
                                + " chunks");
            }
        }

        return runEnvelope(envelope, remark.getChunkCount(), txHash, blockHash, height, mainBlock,
                true, context, false);
    }

    /**
     * Executes an envelope with the current state. When {@code persist} is {@code false} the call
     * is read-only (RPC {@code xdag_callContract}) and no fee is charged.
     */
    private XrcExecutionResult runEnvelope(XrcEnvelope envelope, int chunkCount, byte[] txHash,
                                           byte[] blockHash, long height, Block mainBlock, boolean persist,
                                           XrcBlockContext context, boolean readOnly) {
        Bytes coinbase = context == null ? coinbase(mainBlock) : context.getCoinbase();
        XrcBlockEnv blockEnv = new XrcBlockEnv(mainBlock, coinbase, PROTOCOL_BLOCK_GAS_LIMIT);
        XrcBlockEnv.XrcBlockStore blockStoreAdapter =
                new XrcBlockEnv.XrcBlockStore(this::blockHashByNumber);
        XrcRepository repository = new XrcRepository(contractStore, ledger, envelope.getSender(), envelope.getNonce());

        long gasPrice = readOnly ? 0L : envelope.getGasPrice();
        long baseFee = readOnly || context == null ? 0L : context.getBaseFee();
        XrcTransaction transaction = new XrcTransaction(envelope, gasPrice, chunkCount);
        long gasUsedInBlock = context == null ? 0L : context.getGasUsed();
        TransactionExecutor executor = new TransactionExecutor(transaction, blockEnv, repository,
                blockStoreAdapter, evmSpec, new ProgramInvokeFactoryImpl(), gasUsedInBlock);

        TransactionReceipt evmReceipt;
        try {
            evmReceipt = executor.run();
        } catch (Throwable t) {
            log.warn("XRC transaction {} failed: {}", Bytes32.wrap(txHash).toHexString(), t.toString());
            return failLate(envelope, txHash, blockHash, height, persist,
                    "execution error: " + t.getMessage());
        }
        if (evmReceipt == null) {
            return failLate(envelope, txHash, blockHash, height, persist,
                    "rejected: insufficient balance, gas below intrinsic cost, or nonce mismatch");
        }

        boolean success = evmReceipt.isSuccess();
        long gasUsed = evmReceipt.getGasUsed();
        long feePaid;
        try {
            feePaid = Math.multiplyExact(gasUsed, gasPrice);
        } catch (ArithmeticException e) {
            return failLate(envelope, txHash, blockHash, height, persist, "gas fee overflow");
        }
        if (persist && context != null) {
            try {
                context.addGasUsed(gasUsed);
                context.addPayloadChunks(envelope.getSender(), chunkCount);
            } catch (IllegalStateException e) {
                return failLate(envelope, txHash, blockHash, height, persist, e.getMessage());
            }
        }

        // EIP-1559-style split: the base-fee part is burned and only the tip above the base fee is
        // paid to the miner. If the block has no coinbase, the whole fee is burned, consistently
        // on success and failure.
        long feeBurned = XrcConstants.BURN_BASE_FEE ? Math.multiplyExact(baseFee, gasUsed) : 0L;
        long minerFee = feePaid - feeBurned;
        if (minerFee < 0) {
            return failLate(envelope, txHash, blockHash, height, persist, "gas price below base fee");
        }
        if (isZeroAddress(coinbase)) {
            feeBurned = feePaid;
            minerFee = 0L;
        }

        Bytes contract = envelope.getOp() == XrcOp.CREATE
                ? Bytes.wrap(HashUtils.calcNewAddress(envelope.getSender().toArray(), envelope.getNonce()))
                : envelope.getTo();
        String error = "";
        if (!success) {
            if (gasUsed >= envelope.getGasLimit()) {
                error = "out of gas";
            } else {
                error = evmReceipt.getReturnData().isEmpty() && evmReceipt.getLogs().isEmpty()
                        ? "execution reverted"
                        : "execution failed";
            }
        }
        List<XrcLog> logs = success ? XrcExecutionResult.toXrcLogs(evmReceipt.getLogs()) : new ArrayList<>();
        XrcReceipt receipt = new XrcReceipt(txHash, blockHash, height,
                envelope.getSender().toArray(), contract.toArray(), envelope.getOp(), success,
                gasUsed, gasPrice, feePaid, feeBurned, minerFee, envelope.getValue(),
                evmReceipt.getReturnData(), logs, error);

        if (persist) {
            if (success) {
                try {
                    if (minerFee > 0) {
                        repository.addBalance(coinbase, BigInteger.valueOf(minerFee));
                    }
                    long storageDeposit = chargeStorageDeposit(envelope.getSender(), repository);
                    persistTransaction(txHash, blockHash, height, repository, receipt,
                            context == null ? gasUsed : context.getGasUsed(), storageDeposit);
                } catch (Throwable t) {
                    log.error("Failed to persist XRC state for tx {}", Bytes32.wrap(txHash).toHexString(), t);
                    // The transaction is already part of the main chain. If its state could not
                    // be committed (or rolled back), the local database may no longer match the
                    // chain, so stop extending contract state instead of continuing silently.
                    markCorrupted("Failed to persist XRC state for tx "
                            + Bytes32.wrap(txHash).toHexString(), t);
                    storeReceipt(receipt);
                    return new XrcExecutionResult(false, gasUsed, evmReceipt.getReturnData(),
                            contract, "state commit failed: " + t.getMessage(), receipt);
                }
            } else {
                settleGas(envelope, txHash, blockHash, height, coinbase, gasUsed, gasPrice, feePaid,
                        feeBurned, minerFee, receipt);
            }
        }
        return new XrcExecutionResult(success, gasUsed, evmReceipt.getReturnData(), contract, error, receipt);
    }

    /**
     * Applies the gas payment of a failed execution. Contract state and value transfers are
     * discarded, but the consumed gas is still paid to the miner (Ethereum semantics).
     */
    private void settleGas(XrcEnvelope envelope, byte[] txHash, byte[] blockHash, long height,
                           Bytes coinbase, long gasUsed, long gasPrice, long feePaid, long feeBurned,
                           long minerFee, XrcReceipt receipt) {
        if (feePaid <= 0) {
            storeReceipt(receipt);
            return;
        }
        XrcRepository settlement = new XrcRepository(contractStore, ledger, envelope.getSender(),
                envelope.getNonce());
        settlement.addBalance(envelope.getSender(), BigInteger.valueOf(-feePaid));
        if (minerFee > 0 && !isZeroAddress(coinbase)) {
            settlement.addBalance(coinbase, BigInteger.valueOf(minerFee));
        }
        persistTransaction(txHash, blockHash, height, settlement, receipt, gasUsed, 0L);
    }

    private XrcExecutionResult failLate(XrcEnvelope envelope, byte[] txHash, byte[] blockHash, long height,
                                        boolean persist, String error) {
        Bytes contract = envelope.getOp() == XrcOp.CREATE
                ? Bytes.wrap(HashUtils.calcNewAddress(envelope.getSender().toArray(), envelope.getNonce()))
                : envelope.getTo();
        XrcReceipt receipt = new XrcReceipt(txHash, blockHash, height, envelope.getSender().toArray(),
                contract.toArray(), envelope.getOp(), false, 0, envelope.getGasPrice(), 0, 0, 0,
                envelope.getValue(), Bytes.EMPTY, new ArrayList<>(), error);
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
        return blockStore == null ? null : blockStore.getBlockByHash(hash, true);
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
        Address coinbase = mainBlock == null ? null : mainBlock.getCoinBase();
        if (coinbase == null) {
            return Bytes.wrap(new byte[20]);
        }
        return BasicUtils.hash2byte(coinbase.getAddress());
    }

    private static boolean isZeroAddress(Bytes address) {
        for (byte b : address.toArray()) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------
    // persistence
    // ------------------------------------------------------------------

    /**
     * Charges the refundable storage deposit for the net state growth of a transaction and credits
     * refunds for freed slots or code. Deposits are paid by the transaction sender and are capped
     * by the balance that remains after the gas payment, so this can never make a valid
     * transaction fail after execution.
     *
     * @return the change of the protocol deposit pool (positive: paid in, negative: refunded)
     */
    private long chargeStorageDeposit(Bytes sender, XrcRepository repository) {
        long netBytes = 0;
        for (Map.Entry<Bytes, DataWord> entry : repository.getStorage().entrySet()) {
            byte[] old = contractStore.get(entry.getKey().toArray());
            boolean existed = old != null && !allZero(old);
            boolean present = entry.getValue() != null && !entry.getValue().isZero();
            if (!existed && present) {
                netBytes += 32;
            } else if (existed && !present) {
                netBytes -= 32;
            }
        }
        for (Map.Entry<Bytes, XrcAccount> entry : repository.getAccounts().entrySet()) {
            XrcAccount old = contractStore.getAccount(entry.getKey());
            int oldLength = old == null ? 0 : old.getCode().length;
            int newLength = entry.getValue() == null ? 0 : entry.getValue().getCode().length;
            netBytes += newLength - oldLength;
        }
        if (netBytes == 0) {
            return 0;
        }
        if (netBytes > 0) {
            long requested = safeDeposit(netBytes);
            BigInteger available = repository.getBalance(sender);
            long paid = available.min(BigInteger.valueOf(requested)).longValue();
            if (paid <= 0) {
                return 0;
            }
            repository.addBalance(sender, BigInteger.valueOf(-paid));
            return paid;
        }
        long refund = Math.min(safeDeposit(-netBytes), getStorageDepositPool());
        if (refund <= 0) {
            return 0;
        }
        repository.addBalance(sender, BigInteger.valueOf(refund));
        return -refund;
    }

    private static long safeDeposit(long bytes) {
        try {
            return Math.multiplyExact(bytes, XrcConstants.STORAGE_DEPOSIT_PER_BYTE);
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }

    /**
     * Native units destroyed by contract gas fees since genesis. The value is persisted in the
     * contract state and journaled, so it is restored on a reorg and travels with a snapshot.
     */
    public long getBurnedSupplyNative() {
        byte[] raw = contractStore.getMeta(XrcContractStore.META_BURNED_SUPPLY);
        return raw == null ? 0L : Bytes.wrap(raw).toLong();
    }

    /**
     * Converts native ledger units (2^32 per XDAG) to the nano-XDAG unit used by {@link XAmount}
     * for display and aggregate accounting.
     */
    public static long nativeToNano(long nativeUnits) {
        if (nativeUnits == 0L) {
            return 0L;
        }
        return BigInteger.valueOf(nativeUnits)
                .multiply(BigInteger.valueOf(1_000_000_000L))
                .divide(BigInteger.ONE.shiftLeft(32))
                .longValue();
    }

    /** Native units currently held as refundable storage deposits. */
    public long getStorageDepositPool() {
        byte[] raw = contractStore.getMeta(XrcContractStore.META_STORAGE_DEPOSIT_POOL);
        return raw == null ? 0L : Bytes.wrap(raw).toLong();
    }

    private static boolean allZero(byte[] value) {
        for (byte b : value) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    private void persistTransaction(byte[] txHash, byte[] blockHash, long height, XrcRepository repository,
                                    XrcReceipt receipt, long blockGasUsed, long depositPoolDelta) {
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

        // 3. balances (gas fee, miner reward, value transfers)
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

        // 4. storage deposit pool: deposits are held by the protocol, refunds are paid from it
        if (depositPoolDelta != 0) {
            byte[] poolKey = XrcContractStore.metaKey(XrcContractStore.META_STORAGE_DEPOSIT_POOL);
            byte[] oldPool = contractStore.get(poolKey);
            long pool = oldPool == null ? 0L : Bytes.wrap(oldPool).toLong();
            long updated = Math.max(0L, pool + depositPoolDelta);
            journal.add(XrcJournal.Entry.state(poolKey, oldPool));
            puts.put(poolKey, longToBytes(updated));
        }

        // 5. Closed accounting: the burned base fee disappears from the money supply, and storage
        // deposits move native units out of address balances into the protocol deposit pool (or
        // back). AMOUNT_SUM mirrors the actual sum of address balances and is journaled so that a
        // reorg restores it exactly.
        long burnedDelta = Math.max(0L, receipt.getFeeBurned());
        if (burnedDelta != 0) {
            byte[] burnedKey = XrcContractStore.metaKey(XrcContractStore.META_BURNED_SUPPLY);
            byte[] oldBurned = contractStore.get(burnedKey);
            long burned = oldBurned == null ? 0L : Bytes.wrap(oldBurned).toLong();
            long updated;
            try {
                updated = Math.addExact(burned, burnedDelta);
            } catch (ArithmeticException e) {
                updated = Long.MAX_VALUE;
            }
            journal.add(XrcJournal.Entry.state(burnedKey, oldBurned));
            puts.put(burnedKey, longToBytes(updated));
        }
        long amountSumDelta;
        try {
            amountSumDelta = Math.addExact(-burnedDelta, -depositPoolDelta);
        } catch (ArithmeticException e) {
            amountSumDelta = Long.MIN_VALUE / 2;
        }
        if (amountSumDelta != 0) {
            XAmount oldSum = addressStore.getAllBalance();
            XAmount delta = XAmount.ofXAmount(Math.abs(amountSumDelta));
            XAmount newSum = amountSumDelta > 0 ? oldSum.add(delta) : oldSum.subtract(delta);
            if (newSum.isNegative()) {
                newSum = XAmount.ZERO;
            }
            journal.add(XrcJournal.Entry.amountSum(longToBytes(oldSum.toXAmount().toLong())));
            addressStore.updateAllBalance(newSum);
        }

        byte[] oldDigest = getStateDigest().toArray();
        if (journal.isEmpty()) {
            storeReceipt(receipt);
            return;
        }
        byte[] receiptBytes = receipt.serialize();
        byte[] newDigest = computeDigest(oldDigest, txHash, puts, deletes, balanceUpdates, receiptBytes);
        XrcJournal journalRecord = new XrcJournal(txHash, blockHash, height, oldDigest, newDigest, journal);
        contractStore.put(XrcContractStore.journalKey(Bytes.wrap(txHash)), journalRecord.serialize());
        puts.put(XrcContractStore.journalIndexKey(height, Bytes.wrap(txHash)), txHash);

        try {
            balanceUpdates.forEach(ledger::setBalance);

            puts.put(XrcContractStore.metaKey(XrcContractStore.META_STATE_DIGEST), newDigest);
            puts.put(XrcContractStore.metaKey(XrcContractStore.META_LAST_HEIGHT), longToBytes(height));
            // The in-progress gas record is written atomically with the transaction state; a crash
            // therefore either has both the state and the gas record, or neither.
            puts.put(XrcGasMarket.pendingHeightKey(), longToBytes(height));
            puts.put(XrcGasMarket.pendingGasUsedKey(), longToBytes(blockGasUsed));
            puts.put(XrcContractStore.metaKey(XrcContractStore.META_LAST_JOURNAL), txHash);
            puts.put(XrcContractStore.receiptKey(Bytes.wrap(txHash)), receiptBytes);
            puts.put(XrcContractStore.receiptIndexKey(height, Bytes.wrap(txHash)), txHash);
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
        Bytes32 hash = Bytes32.wrap(receipt.getTxHash());
        contractStore.put(XrcContractStore.receiptKey(hash), receipt.serialize());
        contractStore.put(XrcContractStore.receiptIndexKey(receipt.getMainHeight(), hash),
                receipt.getTxHash());
    }

    public void revert(Block txBlock) {
        if (contractStore == null) {
            return;
        }
        try {
            revertInternal(txBlock);
        } catch (Throwable t) {
            markCorrupted("Failed to revert XRC transaction " + txBlock.getHashLow().toHexString(), t);
        }
    }

    public boolean isStateCorrupted() {
        return stateCorrupted;
    }

    /**
     * Records an integrity failure discovered outside the engine (for example a referenced block
     * disappearing during main-chain application). Contract state must not be extended afterwards.
     */
    public void markIntegrityFailure(String reason) {
        markCorrupted(reason, null);
    }

    private void revertInternal(Block txBlock) {
        byte[] txHash = txBlock.getHashLow().toArray();
        Bytes32 txHash32 = Bytes32.wrap(txHash);
        byte[] journalBytes = contractStore.get(XrcContractStore.journalKey(txHash32));
        byte[] receiptBytes = contractStore.get(XrcContractStore.receiptKey(txHash32));
        XrcReceipt receipt = receiptBytes == null ? null : XrcReceipt.deserialize(receiptBytes);
        if (journalBytes != null) {
            XrcJournal journal = XrcJournal.deserialize(journalBytes);
            applyUndo(journal);
            contractStore.delete(XrcContractStore.journalKey(txHash32));
            contractStore.delete(XrcContractStore.journalIndexKey(journal.getMainHeight(), txHash32));
            byte[] lastJournal = contractStore.getMeta(XrcContractStore.META_LAST_JOURNAL);
            if (lastJournal != null && Arrays.equals(lastJournal, txHash)) {
                contractStore.delete(XrcContractStore.metaKey(XrcContractStore.META_LAST_JOURNAL));
            }
            log.debug("Reverted XRC transaction {} at height {}", Bytes32.wrap(txHash).toHexString(),
                    journal.getMainHeight());
        } else {
            XrcRemark remark = XrcRemark.parse(
                    txBlock.getInfo() == null ? null : txBlock.getInfo().getRemark());
            if (remark == null) {
                // The engine is invoked for every block that is unwound, including main blocks,
                // link blocks, payload blocks and ordinary transactions. Only an XRC transaction
                // owns contract state and therefore an undo journal.
                return;
            }
            // A failed transaction with no consumed gas has no state changes and is recorded by
            // its receipt alone. Everything else that claims to be XRC must own a journal; a
            // missing one means the database lost a committed or recovered state write.
            boolean stateChangesExpected = receipt == null || receipt.isSuccess()
                    || receipt.getFeePaid() > 0;
            if (stateChangesExpected) {
                throw new IllegalStateException("missing undo journal for applied XRC transaction "
                        + txHash32.toHexString());
            }
            deleteReceipt(txHash32, receipt);
            return;
        }
        deleteReceipt(txHash32, receipt);
    }

    private void deleteReceipt(Bytes32 txHash, XrcReceipt receipt) {
        contractStore.delete(XrcContractStore.receiptKey(txHash));
        if (receipt != null) {
            contractStore.delete(XrcContractStore.receiptIndexKey(receipt.getMainHeight(), txHash));
        }
    }

    private void applyUndo(XrcJournal journal) {
        Map<byte[], byte[]> puts = new LinkedHashMap<>();
        List<byte[]> deletes = new ArrayList<>();
        List<XrcJournal.Entry> balances = new ArrayList<>();
        List<XrcJournal.Entry> states = new ArrayList<>();
        List<XrcJournal.Entry> amountSums = new ArrayList<>();
        for (XrcJournal.Entry entry : journal.getEntries()) {
            if (entry.type == XrcJournal.ENTRY_BALANCE) {
                balances.add(entry);
            } else if (entry.type == XrcJournal.ENTRY_AMOUNT_SUM) {
                amountSums.add(entry);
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
        for (XrcJournal.Entry entry : amountSums) {
            long oldValue = entry.hadOldValue ? Bytes.wrap(entry.oldValue).toLong() : 0L;
            addressStore.updateAllBalance(XAmount.ofXAmount(oldValue));
        }
        contractStore.putMeta(XrcContractStore.META_STATE_DIGEST, journal.getOldDigest());
    }

    public void recoverPendingJournals() {
        try {
            byte[] digest = contractStore.getMeta(XrcContractStore.META_STATE_DIGEST);
            byte[] lastJournal = contractStore.getMeta(XrcContractStore.META_LAST_JOURNAL);
            long lastHeight = getLastAppliedHeight();
            List<org.apache.commons.lang3.tuple.Pair<byte[], byte[]>> journals =
                    contractStore.prefix(new byte[] {XrcConstants.STATE_JOURNAL});
            for (org.apache.commons.lang3.tuple.Pair<byte[], byte[]> row : journals) {
                XrcJournal journal = XrcJournal.deserialize(row.getValue());
                if (journal == null) {
                    contractStore.delete(row.getKey());
                    continue;
                }
                if (lastJournal != null && Arrays.equals(lastJournal, journal.getTxHash())) {
                    continue;
                }
                if (digest != null && Arrays.equals(journal.getNewDigest(), digest)) {
                    contractStore.putMeta(XrcContractStore.META_LAST_JOURNAL, journal.getTxHash());
                    continue;
                }
                if (digest == null || Arrays.equals(journal.getOldDigest(), digest)) {
                    log.warn("Rolling back uncommitted XRC journal {}",
                            Bytes32.wrap(journal.getTxHash()).toHexString());
                    applyUndo(journal);
                    contractStore.delete(row.getKey());
                    continue;
                }
                if (journal.getMainHeight() > lastHeight) {
                    // A journal above the applied height must extend the current digest. If it
                    // matches neither the pre-image nor the post-image, a state write was lost or
                    // reordered; fail stop instead of extending an unknown state.
                    markCorrupted("XRC journal " + Bytes32.wrap(journal.getTxHash()).toHexString()
                            + " at height " + journal.getMainHeight()
                            + " matches neither the current nor the previous state digest", null);
                    return;
                }
                // Otherwise this is a committed journal retained for the 256-block reorg window.
            }
        } catch (Throwable t) {
            markCorrupted("Failed to recover pending XRC journals", t);
        }
    }

    /**
     * Removes journals and receipts that are older than their retention windows. Receipts remain
     * queryable for {@link XrcConstants#RECEIPT_RETENTION_BLOCKS} main blocks; undo journals are
     * kept for the reorg window {@link XrcConstants#JOURNAL_RETENTION_BLOCKS}.
     */
    /**
     * Records that {@code txHash} paid for the payload chain at {@code head}. Called when the
     * payload blocks are promoted from the memory pool into the block store.
     */
    public void onPayloadChainPromoted(org.apache.tuweni.bytes.Bytes32 head,
                                       org.apache.tuweni.bytes.Bytes32 txHash,
                                       int chunkCount, long height) {
        payloadLifecycle.retain(head, txHash, chunkCount, height);
    }

    /**
     * Number of payload chains promoted but not yet applied by a main block.
     */
    public int trackedPayloadChains() {
        return payloadLifecycle.trackedChains();
    }

    /**
     * Reclaims payload chains whose transaction never reached the main chain. Runs after a main
     * block finished so that the work is bounded by the number of pending chains.
     */
    public int sweepPayloadChains(long height) {
        return payloadLifecycle.sweep(blockStore, height);
    }

    private void prune(long finishedHeight) {
        if (xrcSpec != null && xrcSpec.isXrcArchiveMode()) {
            return;
        }
        gasMarket.pruneBefore(finishedHeight);
        pruneGasDigests(finishedHeight);
        long journalHeight = finishedHeight - XrcConstants.JOURNAL_RETENTION_BLOCKS;
        if (journalHeight > 0) {
            for (org.apache.commons.lang3.tuple.Pair<byte[], byte[]> row
                    : contractStore.prefix(XrcContractStore.journalHeightPrefix(journalHeight))) {
                contractStore.delete(XrcContractStore.journalKey(Bytes.wrap(row.getValue())));
                contractStore.delete(row.getKey());
            }
        }
        long receiptHeight = finishedHeight - XrcConstants.RECEIPT_RETENTION_BLOCKS;
        if (receiptHeight > 0) {
            for (org.apache.commons.lang3.tuple.Pair<byte[], byte[]> row
                    : contractStore.prefix(XrcContractStore.receiptHeightPrefix(receiptHeight))) {
                contractStore.delete(XrcContractStore.receiptKey(Bytes.wrap(row.getValue())));
                contractStore.delete(row.getKey());
            }
        }
    }

    /**
     * Deletes state digests that are older than the retention window. They are only needed to
     * recover a crash and to unwind a reorg, both bounded by the journal window.
     */
    private void pruneGasDigests(long finishedHeight) {
        long cutoff = finishedHeight - XrcConstants.GAS_DIGEST_RETENTION_BLOCKS;
        if (cutoff <= 0) {
            return;
        }
        byte[] prefix = XrcContractStore.metaPrefix("gasDigest/");
        for (org.apache.commons.lang3.tuple.Pair<byte[], byte[]> row : contractStore.prefix(prefix)) {
            String name = new String(row.getKey(), java.nio.charset.StandardCharsets.UTF_8).substring(1);
            try {
                long height = Long.parseLong(name.substring("gasDigest/".length()));
                if (height < cutoff) {
                    contractStore.delete(row.getKey());
                }
            } catch (RuntimeException ignored) {
                // Not a digest record; leave it alone.
            }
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

    /**
     * State digest of one committed transaction: contract state changes, balance deltas and the
     * persisted receipt (which also carries the logs). The three sections are length-prefixed so
     * that no two different states can produce the same byte stream.
     */
    static byte[] computeDigest(byte[] previous, byte[] txHash, Map<byte[], byte[]> puts,
                                Collection<byte[]> deletes, Map<Bytes, BigInteger> balanceUpdates,
                                byte[] receiptBytes) {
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

        List<Bytes> addresses = new ArrayList<>(balanceUpdates.keySet());
        addresses.sort((a, b) -> UNSIGNED_COMPARATOR.compare(a.toArray(), b.toArray()));
        out.writeBytes("balance".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        out.writeBytes(intToBytes(addresses.size()));
        for (Bytes address : addresses) {
            byte[] key = address.toArray();
            byte[] value = unsignedBytes(balanceUpdates.get(address));
            out.writeBytes(intToBytes(key.length));
            out.writeBytes(key);
            out.writeBytes(intToBytes(value.length));
            out.writeBytes(value);
        }

        out.writeBytes("receipt".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (receiptBytes == null) {
            out.writeBytes(intToBytes(-1));
        } else {
            out.writeBytes(intToBytes(receiptBytes.length));
            out.writeBytes(receiptBytes);
        }

        return io.xdag.crypto.hash.HashUtils.sha256(Bytes.wrap(out.toByteArray())).toArray();
    }

    /** Canonical unsigned big-endian bytes of a non-negative balance. */
    private static byte[] unsignedBytes(BigInteger value) {
        byte[] raw = value.toByteArray();
        if (raw.length > 1 && raw[0] == 0) {
            return Arrays.copyOfRange(raw, 1, raw.length);
        }
        return raw;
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
     * Read-only contract call (`eth_call` equivalent). No state is persisted and no fee is
     * charged, so the sender balance only matters for a non-zero call value.
     */
    public XrcExecutionResult call(Bytes from20, Bytes to20, Bytes data, long gas, long value, boolean create) {
        return call(from20, to20, data, gas, value, create, XrcConstants.READ_ONLY_GAS_CAP);
    }

    /**
     * Read-only call with an explicit gas cap. Gas estimation uses the per-transaction cap rather
     * than the unauthenticated read-only cap so that deployments above 1,000,000 gas can be
     * estimated.
     */
    public XrcExecutionResult call(Bytes from20, Bytes to20, Bytes data, long gas, long value,
                                   boolean create, long gasCap) {
        if (stateCorrupted) {
            return XrcExecutionResult.failed(
                    "contract state is corrupted; resync required", null);
        }
        if (!readOnlySlots.tryAcquire()) {
            return XrcExecutionResult.failed("node is busy executing read-only contract calls", null);
        }
        try {
            Block head = currentHead();
            if (head == null) {
                return XrcExecutionResult.failed("no main block available", null);
            }
            Bytes sender = from20 == null ? Bytes.wrap(new byte[20]) : from20;
            if (sender.size() != 20) {
                return XrcExecutionResult.failed("sender must be 20 bytes", null);
            }
            long nonce = Math.max(1, ledger.getNonce(sender) + 1);
            long effectiveCap = Math.max(1L, Math.min(gasCap, PROTOCOL_MAX_GAS_LIMIT));
            long gasLimit = gas <= 0 ? effectiveCap : Math.min(gas, effectiveCap);
            XrcEnvelope envelope;
            try {
                long price = Math.max(1L, getBaseFee());
                envelope = create
                        ? XrcEnvelope.create(XrcOp.CREATE, chainId, nonce, gasLimit, price, value, sender,
                                Bytes.EMPTY, data)
                        : XrcEnvelope.create(XrcOp.CALL, chainId, nonce, gasLimit, price, value, sender, to20, data);
                envelope.validate(chainId, PROTOCOL_MAX_GAS_LIMIT);
            } catch (Throwable t) {
                return XrcExecutionResult.failed(t.getMessage(), null);
            }
            int chunkCount = XrcPayload.chunkCount(envelope);
            return runEnvelope(envelope, chunkCount, new byte[32], head.getHashLow().toArray(),
                    head.getInfo().getHeight(), head, false, null, true);
        } finally {
            readOnlySlots.release();
        }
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

    /**
     * Best effort gas bid of a transaction, used as the miner ordering key of the orphan pool.
     * The value is the maximum gas cost converted to nano XDAG; it never affects consensus.
     */
    public XAmount gasBid(Block txBlock) {
        try {
            XrcEnvelope envelope = envelopeOf(txBlock);
            if (envelope == null) {
                return XAmount.ZERO;
            }
            // The base fee is burned, so only the tip above it is revenue for the miner. Ordering
            // the orphan pool by gasLimit * gasPrice would overvalue a transaction whose whole bid
            // is consumed by the burn.
            long tipPerGas = Math.max(0L, envelope.getGasPrice() - getBaseFee());
            BigInteger nativeTip = BigInteger.valueOf(tipPerGas)
                    .multiply(BigInteger.valueOf(envelope.getGasLimit()));
            BigInteger nano = nativeTip.multiply(BigInteger.valueOf(1_000_000_000L))
                    .divide(BigInteger.valueOf(1L << 32));
            if (nano.signum() == 0) {
                return XAmount.ZERO;
            }
            if (nano.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
                return XAmount.of(Long.MAX_VALUE);
            }
            return XAmount.of(nano.longValueExact());
        } catch (Throwable t) {
            return XAmount.ZERO;
        }
    }

    /**
     * Gas limit declared by an XRC transaction block, or zero when the block is not an XRC
     * transaction. Miners use this to keep the sum of packed gas limits inside the block gas
     * limit.
     */
    public long gasLimitOf(Block txBlock) {
        try {
            XrcEnvelope envelope = envelopeOf(txBlock);
            return envelope == null ? 0L : envelope.getGasLimit();
        } catch (Throwable t) {
            return 0L;
        }
    }

    private XrcEnvelope envelopeOf(Block txBlock) {
        if (txBlock == null || txBlock.getInfo() == null) {
            return null;
        }
        try {
            XrcRemark remark = XrcRemark.parse(txBlock.getInfo().getRemark());
            if (remark == null) {
                return null;
            }
            return XrcEnvelope.decode(XrcPayload.reassemble(txBlock, this::lookupRawBlock, remark));
        } catch (XrcValidationException e) {
            return null;
        }
    }

    public static String formatNative(BigInteger value) {
        return value.toString();
    }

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
        status.put("blockGasLimit", PROTOCOL_BLOCK_GAS_LIMIT);
        status.put("blockGasTarget", XrcConstants.BLOCK_GAS_TARGET);
        status.put("baseFee", getBaseFee());
        status.put("suggestedGasPrice", getSuggestedGasPrice());
        status.put("lastBlockGasUsed", getLastBlockGasUsed());
        status.put("maxPayloadBytes", maxPayloadChunks * XrcConstants.CHUNK_BYTES);
        status.put("lastAppliedHeight", getLastAppliedHeight());
        status.put("stateDigest", getStateDigest().toHexString());
        status.put("stateCorrupted", stateCorrupted);
        status.put("burnedSupplyNative", getBurnedSupplyNative());
        status.put("storageDepositPoolNative", getStorageDepositPool());
        status.put("nativeUnitsPerXdag", "4294967296");
        return status;
    }

    public XrcContractStore getContractStore() {
        return contractStore;
    }

    public XrcLedger getLedger() {
        return ledger;
    }
}
