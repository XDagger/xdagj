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
 * <p>Users bid {@code gasPrice >= baseFee}; the whole fee is paid to the main block miner.
 * There is no burn and no minimum gas fee. The base fee and per-block gas usage are persisted
 * under the {@code CONTRACT} database so that a reorganization can restore the previous value.</p>
 */
public class XrcGasMarket {

    private static final byte[] META_CURRENT_BASE_FEE = "currentBaseFee".getBytes(StandardCharsets.UTF_8);
    private static final byte[] META_LAST_BLOCK_GAS_USED = "lastBlockGasUsed".getBytes(StandardCharsets.UTF_8);
    private static final byte[] META_LAST_BLOCK_HEIGHT = "lastBlockHeight".getBytes(StandardCharsets.UTF_8);

    private final XrcContractStore store;

    public XrcGasMarket(XrcContractStore store) {
        this.store = store;
    }

    /**
     * Base fee applied by the main block at the given height.
     */
    public long baseFeeAt(long height) {
        byte[] raw = store.get(baseFeeKey(height));
        return raw == null ? XrcConstants.INITIAL_BASE_FEE : clampBaseFee(bytesToLong(raw));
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

    /**
     * Persists the gas usage of a finished main block and the base fee for the next block.
     */
    public void commitBlock(XrcBlockContext context) {
        long height = context.getHeight();
        long gasUsed = context.getGasUsed();
        long nextBaseFee = nextBaseFee(context.getBaseFee(), gasUsed);

        Map<byte[], byte[]> puts = new LinkedHashMap<>();
        puts.put(gasUsedKey(height), longToBytes(gasUsed));
        puts.put(baseFeeKey(height + 1), longToBytes(nextBaseFee));
        puts.put(XrcContractStore.metaKey(META_CURRENT_BASE_FEE), longToBytes(nextBaseFee));
        puts.put(XrcContractStore.metaKey(META_LAST_BLOCK_GAS_USED), longToBytes(gasUsed));
        puts.put(XrcContractStore.metaKey(META_LAST_BLOCK_HEIGHT), longToBytes(height));
        store.writeBatch(puts, java.util.List.of());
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
