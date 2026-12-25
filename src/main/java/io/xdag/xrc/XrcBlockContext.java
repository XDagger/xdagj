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

import org.apache.tuweni.bytes.Bytes;

import java.util.HashMap;
import java.util.Map;

/**
 * Gas accounting state shared by all contract transactions applied by one main block.
 *
 * <p>The base fee is fixed for the block (loaded from the state written when the previous main
 * block finished) while the used gas accumulates as transactions are executed. The context is
 * also used to reject a transaction before execution when its gas limit would exceed the
 * remaining aggregate block gas budget.</p>
 */
public final class XrcBlockContext {

    private final long height;
    private final long baseFee;
    private final long gasLimit;
    private final Bytes coinbase;
    private long gasUsed;
    private long payloadChunksUsed;
    private final Map<Bytes, Integer> payloadChunksBySender = new HashMap<>();

    public XrcBlockContext(long height, long baseFee, long gasLimit, Bytes coinbase) {
        this(height, baseFee, gasLimit, coinbase, 0L);
    }

    public XrcBlockContext(long height, long baseFee, long gasLimit, Bytes coinbase, long gasUsed) {
        this.height = height;
        this.baseFee = baseFee;
        this.gasLimit = gasLimit;
        this.coinbase = coinbase == null ? Bytes.wrap(new byte[20]) : coinbase;
        this.gasUsed = gasUsed;
    }

    public long getHeight() {
        return height;
    }

    public long getBaseFee() {
        return baseFee;
    }

    public long getGasLimit() {
        return gasLimit;
    }

    public Bytes getCoinbase() {
        return coinbase;
    }

    public long getGasUsed() {
        return gasUsed;
    }

    public long remainingGas() {
        return Math.max(0L, gasLimit - gasUsed);
    }

    /**
     * A transaction can only be included when its full gas limit fits into the remaining block
     * budget (the same rule Ethereum applies to block inclusion).
     */
    public boolean canFit(long txGasLimit) {
        return txGasLimit > 0 && gasUsed <= gasLimit - txGasLimit;
    }

    /**
     * Whether the payload chain of {@code sender} still fits into both the per-block and the
     * per-address payload budget of this block.
     */
    public boolean canFitPayload(Bytes sender, int chunks) {
        if (chunks <= 0) {
            return true;
        }
        if (payloadChunksUsed > XrcConstants.MAX_PAYLOAD_CHUNKS_PER_BLOCK - chunks) {
            return false;
        }
        int senderUsed = sender == null ? 0 : payloadChunksBySender.getOrDefault(sender, 0);
        return senderUsed <= XrcConstants.MAX_PAYLOAD_CHUNKS_PER_ADDRESS - chunks;
    }

    /**
     * Reserves payload budget for a transaction that the block includes, whether its execution
     * succeeds or not.
     */
    public void addPayloadChunks(Bytes sender, int chunks) {
        if (chunks <= 0) {
            return;
        }
        if (!canFitPayload(sender, chunks)) {
            throw new IllegalStateException("block payload budget exceeded");
        }
        payloadChunksUsed += chunks;
        if (sender != null) {
            payloadChunksBySender.merge(sender.copy(), chunks, Integer::sum);
        }
    }

    public long getPayloadChunksUsed() {
        return payloadChunksUsed;
    }

    public void addGasUsed(long gas) {
        if (gas < 0 || gasUsed > gasLimit - gas) {
            throw new IllegalStateException("block gas budget exceeded: " + gasUsed + " + " + gas + " > " + gasLimit);
        }
        gasUsed += gas;
    }
}
