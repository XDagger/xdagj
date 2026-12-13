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

import io.xdag.evm.client.Transaction;
import org.apache.tuweni.bytes.Bytes;

import java.math.BigInteger;

/**
 * Adapter from an {@link XrcEnvelope} to the EVM transaction interface.
 */
public class XrcTransaction implements Transaction {

    private final XrcEnvelope envelope;
    private final long effectiveGasPrice;
    private final int payloadChunks;

    public XrcTransaction(XrcEnvelope envelope) {
        this(envelope, envelope.getGasPrice(), 0);
    }

    public XrcTransaction(XrcEnvelope envelope, int payloadChunks) {
        this(envelope, envelope.getGasPrice(), payloadChunks);
    }

    /**
     * @param effectiveGasPrice price used for EVM gas accounting; read-only calls pass zero so
     *                          that they do not require the sender to hold gas funds
     * @param payloadChunks     number of payload blocks of the transaction
     */
    public XrcTransaction(XrcEnvelope envelope, long effectiveGasPrice, int payloadChunks) {
        this.envelope = envelope;
        this.effectiveGasPrice = effectiveGasPrice;
        this.payloadChunks = payloadChunks;
    }

    public XrcEnvelope getEnvelope() {
        return envelope;
    }

    public int getPayloadChunks() {
        return payloadChunks;
    }

    @Override
    public boolean isCreate() {
        return envelope.getOp() == XrcOp.CREATE;
    }

    @Override
    public Bytes getFrom() {
        return envelope.getSender();
    }

    @Override
    public Bytes getTo() {
        return envelope.getTo();
    }

    @Override
    public long getNonce() {
        return envelope.getNonce();
    }

    @Override
    public BigInteger getValue() {
        return BigInteger.valueOf(envelope.getValue());
    }

    @Override
    public Bytes getData() {
        return envelope.getData();
    }

    @Override
    public long getGas() {
        return envelope.getGasLimit();
    }

    @Override
    public BigInteger getGasPrice() {
        return BigInteger.valueOf(effectiveGasPrice);
    }
}
