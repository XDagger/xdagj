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

    public XrcTransaction(XrcEnvelope envelope) {
        this.envelope = envelope;
    }

    public XrcEnvelope getEnvelope() {
        return envelope;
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
        return BigInteger.ZERO;
    }
}
