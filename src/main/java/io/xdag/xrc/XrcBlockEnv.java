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

import io.xdag.core.Block;
import io.xdag.utils.XdagTime;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;

import java.math.BigInteger;
import java.util.function.LongFunction;

/**
 * The EVM execution environment for one contract transaction: the enclosing main block provides
 * the block level context (number, timestamp, coinbase, difficulty, gas limit).
 */
public class XrcBlockEnv implements io.xdag.evm.client.Block {

    private final long number;
    private final long timestampSeconds;
    private final Bytes coinbase;
    private final Bytes32 parentHash;
    private final BigInteger difficulty;
    private final long gasLimit;

    public XrcBlockEnv(Block mainBlock, Bytes coinbase20, long gasLimit) {
        this.number = mainBlock.getInfo().getHeight();
        this.timestampSeconds = XdagTime.xdagTimestampToMs(mainBlock.getTimestamp()) / 1000L;
        this.coinbase = coinbase20 == null ? Bytes.wrap(new byte[20]) : coinbase20;
        this.parentHash = mainBlock.getInfo().getMaxDiffLink() == null
                ? Bytes32.ZERO
                : Bytes32.wrap(mainBlock.getInfo().getMaxDiffLink());
        BigInteger diff = mainBlock.getInfo().getDifficulty();
        if (diff == null) {
            diff = BigInteger.ONE;
        }
        // keep the value inside 128 bits so that it always fits into an EVM word
        BigInteger cap = BigInteger.ONE.shiftLeft(127);
        this.difficulty = diff.compareTo(cap) > 0 ? cap : diff;
        this.gasLimit = gasLimit;
    }

    @Override
    public long getGasLimit() {
        return gasLimit;
    }

    @Override
    public Bytes32 getParentHash() {
        return parentHash;
    }

    @Override
    public Bytes getCoinbase() {
        return coinbase;
    }

    @Override
    public long getTimestamp() {
        return timestampSeconds;
    }

    @Override
    public long getNumber() {
        return number;
    }

    @Override
    public BigInteger getDifficulty() {
        return difficulty;
    }

    /**
     * BLOCKHASH resolver backed by main chain lookups.
     */
    public static class XrcBlockStore implements io.xdag.evm.client.BlockStore {

        private final LongFunction<Bytes32> hashByNumber;

        public XrcBlockStore(LongFunction<Bytes32> hashByNumber) {
            this.hashByNumber = hashByNumber;
        }

        @Override
        public Bytes32 getBlockHashByNumber(long index) {
            Bytes32 hash = hashByNumber.apply(index);
            return hash == null ? Bytes32.ZERO : hash;
        }
    }
}
