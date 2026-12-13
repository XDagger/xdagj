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

import io.xdag.evm.chainspec.ConstantinopleSpec;
import io.xdag.evm.client.Transaction;

/**
 * Pinned EVM specification with the XRC payload surcharge added to the intrinsic transaction
 * cost. Every payload block consumes additional DAG storage and propagation bandwidth, so it is
 * charged as gas and counts against the aggregate gas budget of the main block.
 */
public class XrcGasSpec extends ConstantinopleSpec {

    @Override
    public long getTransactionCost(Transaction tx) {
        long cost = super.getTransactionCost(tx);
        if (tx instanceof XrcTransaction xrcTransaction) {
            // The 80-byte envelope header is real calldata and must be priced like the payload.
            byte[] encoded = xrcTransaction.getEnvelope().getEncoded();
            int headerBytes = Math.min(XrcConstants.ENVELOPE_HEADER_BYTES, encoded.length);
            for (int i = 0; i < headerBytes; i++) {
                cost = Math.addExact(cost, encoded[i] == 0
                        ? getFeeSchedule().getTX_ZERO_DATA()
                        : getFeeSchedule().getTX_NO_ZERO_DATA());
            }
            // Payload blocks cost the same per byte as non-zero calldata.
            cost = Math.addExact(cost, Math.multiplyExact(
                    (long) xrcTransaction.getPayloadChunks() * XrcConstants.CHUNK_BYTES,
                    XrcConstants.PAYLOAD_GAS_PER_BYTE));
        }
        return cost;
    }

    /**
     * EVM memory expansion cost for writing the top-level calldata at offset zero.
     */
    public static long memoryExpansionGas(int byteSize) {
        if (byteSize <= 0) {
            return 0L;
        }
        long words = (byteSize + 31L) / 32L;
        return 3L * words + words * words / 512L;
    }
}
