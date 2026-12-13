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

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Deterministic base-fee market of the XRC gas system.
 *
 * <p>The base fee is a protocol reserve price per gas, expressed in native XDAG ledger units.
 * It is loaded when a main block starts and adjusted when that block finishes:</p>
 *
 * <pre>
 *   if gasUsed == target: base fee is unchanged
 *   if gasUsed &gt; target: base fee += max(1, baseFee * (gasUsed-target) / target / 8)
 *   if gasUsed &lt; target: base fee -= max(1, baseFee * (target-gasUsed) / target / 8)
 * </pre>
 *
 * <p>Users bid {@code gasPrice >= baseFee}; the base-fee part of the payment is burned and the
 * tip is paid to the main block miner. A non-zero base-fee floor prevents the market from
 * decaying to a zero-fee regime. Base fee, per-block gas usage and an in-progress gas record are
 * persisted under the {@code CONTRACT} database so a reorganization can restore the previous
 * value and a crash can reconstruct the interrupted block.</p>
 */
public class XrcGasMarket {

    private static final byte[] META_CURRENT_BASE_FEE = "currentBaseFee".getBytes(StandardCharsets.UTF_8);
    private static final byte[] META_LAST_BLOCK_GAS_USED = "lastBlockGasUsed".getBytes(StandardCharsets.UTF_8);
    private static final byte[] META_LAST_BLOCK_HEIGHT = "lastBlockHeight".getBytes(StandardCharsets.UTF_8);
    private static final byte[] META_PENDING_HEIGHT = "pendingGasHeight".getBytes(StandardCharsets.UTF_8);
    private static final byte[] META_PENDING_GAS_USED = "pendingGasUsed".getBytes(StandardCharsets.UTF_8);

    private final XrcContractStore store;
    private final long initialLastHeight;

    public XrcGasMarket(XrcContractStore store) {
        this(store, 0);
    }

    public XrcGasMarket(XrcContractStore store, long activationHeight) {
        this.store = store;
        this.initialLastHeight = Math.max(0L, activationHeight - 1);
    }

    /**
     * Initializes the height marker and recovers a block whose finish record was lost in a crash.
     */
    public long initialize() {
        if (store.getMeta(META_LAST_BLOCK_HEIGHT) == null) {
            store.putMeta(META_LAST_BLOCK_HEIGHT, longToBytes(initialLastHeight));
        }
        repairLatestBaseFee();
        return recoverPending();
    }

    /**
     * Repairs a database written by an earlier build that stored gas usage but not the derived
     * base fee of the next height.
     */
    private void repairLatestBaseFee() {
        long last = lastBlockHeight();
        if (last <= 0 || store.get(gasUsedKey(last)) == null || store.get(baseFeeKey(last + 1)) != null) {
            return;
        }
        long next = nextBaseFee(baseFeeAt(last), gasUsedAt(last));
        Map<byte[], byte[]> puts = new LinkedHashMap<>();
        puts.put(baseFeeKey(last + 1), longToBytes(next));
        puts.put(XrcContractStore.metaKey(META_CURRENT_BASE_FEE), longToBytes(next));
        store.writeBatch(puts, java.util.List.of());
    }

    public long lastBlockHeight() {
        byte[] raw = store.getMeta(META_LAST_BLOCK_HEIGHT);
        return raw == null ? initialLastHeight : bytesToLong(raw);
    }

    /**
     * Reconstructs the final gas record of a block whose process died between the last contract
     * transaction and {@link #commitBlock}.
     */
    public long recoverPending() {
        byte[] pendingHeightRaw = store.getMeta(META_PENDING_HEIGHT);
        if (pendingHeightRaw == null) {
            return -1L;
        }
        long height = bytesToLong(pendingHeightRaw);
        if (store.get(gasUsedKey(height)) != null) {
            clearPending();
            return -1L;
        }
        long gasUsed = bytesToLong(store.getMeta(META_PENDING_GAS_USED));
        long baseFee = baseFeeAt(height);
        long next = nextBaseFee(baseFee, gasUsed);
        writeFinals(height, gasUsed, next);
        clearPending();
        return height;
    }

    /**
     * Starts the gas accounting of a main block. Missing empty blocks caused by an earlier crash
     * are filled with zero usage, and the base-fee record of {@code height} is created or checked.
     */
    public void beginBlock(long height) {
        recoverPending();
        long last = lastBlockHeight();
        if (last + 1 < height) {
            fillGap(last + 1, height - 1);
        }
        ensureBaseFee(height);
        // The pending marker is created by the first contract transaction. A block without
        // contract transactions has no in-progress state to recover.
    }

    public static byte[] pendingHeightKey() {
        return XrcContractStore.metaKey(META_PENDING_HEIGHT);
    }

    public static byte[] pendingGasUsedKey() {
        return XrcContractStore.metaKey(META_PENDING_GAS_USED);
    }

    private void ensureBaseFee(long height) {
        if (store.get(baseFeeKey(height)) != null) {
            return;
        }
        if (height > lastBlockHeight() + 1) {
            throw new IllegalStateException("missing base-fee record for height " + height
                    + " (last recorded height " + lastBlockHeight() + ")");
        }
        store.put(baseFeeKey(height), longToBytes(currentBaseFee()));
    }

    /**
     * Fills heights that have no contract transactions and therefore no gas record, advancing the
     * base fee by one empty block each. This is only used for crash recovery.
     */
    private void fillGap(long from, long to) {
        if (to - from > 10_000L) {
            throw new IllegalStateException("gas-market gap too large to reconstruct (" + from
                    + ".." + to + "); resync from a consistent snapshot");
        }
        long base = currentBaseFee();
        Map<byte[], byte[]> puts = new LinkedHashMap<>();
        for (long height = from; height <= to; height++) {
            long next = nextBaseFee(base, 0L);
            puts.put(gasUsedKey(height), longToBytes(0L));
            puts.put(baseFeeKey(height + 1), longToBytes(next));
            base = next;
        }
        puts.put(XrcContractStore.metaKey(META_CURRENT_BASE_FEE), longToBytes(base));
        puts.put(XrcContractStore.metaKey(META_LAST_BLOCK_HEIGHT), longToBytes(to));
        puts.put(XrcContractStore.metaKey(META_LAST_BLOCK_GAS_USED), longToBytes(0L));
        store.writeBatch(puts, java.util.List.of());
    }

    private void writeFinals(long height, long gasUsed, long nextBaseFee) {
        Map<byte[], byte[]> puts = new LinkedHashMap<>();
        puts.put(gasUsedKey(height), longToBytes(gasUsed));
        puts.put(baseFeeKey(height + 1), longToBytes(nextBaseFee));
        puts.put(XrcContractStore.metaKey(META_CURRENT_BASE_FEE), longToBytes(nextBaseFee));
        puts.put(XrcContractStore.metaKey(META_LAST_BLOCK_GAS_USED), longToBytes(gasUsed));
        puts.put(XrcContractStore.metaKey(META_LAST_BLOCK_HEIGHT), longToBytes(height));
        store.writeBatch(puts, java.util.List.of());
    }

    /**
     * Discards an in-progress block that was not applied, without advancing the base fee.
     */
    public void abortPending() {
        clearPending();
    }

    private void clearPending() {
        store.writeBatch(new LinkedHashMap<>(), java.util.List.of(
                XrcContractStore.metaKey(META_PENDING_HEIGHT),
                XrcContractStore.metaKey(META_PENDING_GAS_USED)));
    }

    /**
     * Base fee applied by the main block at the given height.
     */
    public long baseFeeAt(long height) {
        if (height < 0) {
            return XrcConstants.INITIAL_BASE_FEE;
        }
        byte[] raw = store.get(baseFeeKey(height));
        if (raw != null) {
            return clampBaseFee(bytesToLong(raw));
        }
        if (height <= lastBlockHeight() + 1) {
            // First active block, or a height that predates the gas market.
            return XrcConstants.INITIAL_BASE_FEE;
        }
        throw new IllegalStateException("missing base-fee record for height " + height
                + " (last recorded height " + lastBlockHeight() + ")");
    }

    public long currentBaseFee() {
        byte[] raw = store.getMeta(META_CURRENT_BASE_FEE);
        if (raw == null) {
            return XrcConstants.INITIAL_BASE_FEE;
        }
        return clampBaseFee(bytesToLong(raw));
    }

    public long lastBlockGasUsed() {
        byte[] raw = store.getMeta(META_LAST_BLOCK_GAS_USED);
        return raw == null ? 0L : bytesToLong(raw);
    }

    public long gasUsedAt(long height) {
        byte[] raw = store.get(gasUsedKey(height));
        return raw == null ? 0L : bytesToLong(raw);
    }

    public boolean hasGasUsed(long height) {
        return store.get(gasUsedKey(height)) != null;
    }

    /**
     * Persists the gas usage of a finished main block and the base fee for the next block.
     */
    public void commitBlock(XrcBlockContext context) {
        long height = context.getHeight();
        long gasUsed = context.getGasUsed();
        long nextBaseFee = nextBaseFee(context.getBaseFee(), gasUsed);

        writeFinals(height, gasUsed, nextBaseFee);
        clearPending();
    }

    /**
     * Removes the base-fee record of an unwound main block and restores the preceding value.
     */
    public void unwindBlock(long height) {
        long restored = baseFeeAt(height);
        Map<byte[], byte[]> puts = new LinkedHashMap<>();
        puts.put(XrcContractStore.metaKey(META_CURRENT_BASE_FEE), longToBytes(restored));
        long previousHeight = height - 1;
        puts.put(XrcContractStore.metaKey(META_LAST_BLOCK_HEIGHT), longToBytes(previousHeight));
        puts.put(XrcContractStore.metaKey(META_LAST_BLOCK_GAS_USED),
                longToBytes(previousHeight >= 0 ? gasUsedAt(previousHeight) : 0L));
        store.writeBatch(puts, java.util.List.of(gasUsedKey(height), baseFeeKey(height + 1)));
        clearPending();
    }

    /**
     * Next base fee from the current base fee and the gas used by the block.
     */
    public static long nextBaseFee(long baseFee, long gasUsed) {
        long target = XrcConstants.BLOCK_GAS_TARGET;
        if (gasUsed == target) {
            return clampBaseFee(baseFee);
        }
        BigInteger base = BigInteger.valueOf(baseFee);
        BigInteger difference = BigInteger.valueOf(Math.abs(gasUsed - target));
        BigInteger delta = base.multiply(difference)
                .divide(BigInteger.valueOf(target))
                .divide(BigInteger.valueOf(XrcConstants.BASE_FEE_CHANGE_DENOMINATOR))
                .max(BigInteger.ONE);
        BigInteger result = gasUsed > target ? base.add(delta) : base.subtract(delta);
        if (result.signum() < 0) {
            return XrcConstants.MIN_BASE_FEE;
        }
        return clampBaseFee(result.min(BigInteger.valueOf(XrcConstants.MAX_BASE_FEE)).longValue());
    }

    public static long clampBaseFee(long baseFee) {
        return Math.max(XrcConstants.MIN_BASE_FEE, Math.min(XrcConstants.MAX_BASE_FEE, baseFee));
    }

    private static byte[] baseFeeKey(long height) {
        return XrcContractStore.metaKey(("baseFee/" + height).getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] gasUsedKey(long height) {
        return XrcContractStore.metaKey(("gasUsed/" + height).getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] longToBytes(long value) {
        byte[] out = new byte[8];
        for (int i = 7; i >= 0; i--) {
            out[i] = (byte) value;
            value >>>= 8;
        }
        return out;
    }

    private static long bytesToLong(byte[] value) {
        long result = 0;
        for (int i = 0; i < 8; i++) {
            result = (result << 8) | (value[i] & 0xffL);
        }
        return result;
    }
}
