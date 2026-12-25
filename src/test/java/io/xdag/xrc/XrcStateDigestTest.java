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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;

import org.apache.tuweni.bytes.Bytes;
import org.junit.Test;

import java.math.BigInteger;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The state digest must cover contract state, balances and receipts (C2.3).
 */
public class XrcStateDigestTest {

    private static final byte[] PREVIOUS = new byte[32];
    private static final byte[] TX_HASH = new byte[32];
    private static final Bytes ACCOUNT = Bytes.wrap(new byte[20]);

    private static Map<byte[], byte[]> state() {
        Map<byte[], byte[]> puts = new LinkedHashMap<>();
        puts.put(new byte[] {0x01, 0x02}, new byte[] {0x03});
        return puts;
    }

    private static byte[] digest(Map<byte[], byte[]> puts, Map<Bytes, BigInteger> balances,
                                 byte[] receipt) {
        Collection<byte[]> deletes = List.of();
        return XrcEngine.computeDigest(PREVIOUS, TX_HASH, puts, deletes, balances, receipt);
    }

    @Test
    public void digestIsDeterministic() {
        Map<Bytes, BigInteger> balances = new LinkedHashMap<>();
        balances.put(ACCOUNT, BigInteger.valueOf(100));
        assertArrayEquals(digest(state(), balances, new byte[] {0x01}),
                digest(state(), balances, new byte[] {0x01}));
    }

    @Test
    public void balanceDeltaChangesTheDigest() {
        Map<Bytes, BigInteger> low = new LinkedHashMap<>();
        low.put(ACCOUNT, BigInteger.valueOf(100));
        Map<Bytes, BigInteger> high = new LinkedHashMap<>();
        high.put(ACCOUNT, BigInteger.valueOf(101));

        assertFalse(java.util.Arrays.equals(digest(state(), low, new byte[] {0x01}),
                digest(state(), high, new byte[] {0x01})));
    }

    @Test
    public void receiptAndLogsChangeTheDigest() {
        Map<Bytes, BigInteger> balances = new LinkedHashMap<>();
        balances.put(ACCOUNT, BigInteger.valueOf(100));

        assertFalse(java.util.Arrays.equals(digest(state(), balances, new byte[] {0x01, 0x02}),
                digest(state(), balances, new byte[] {0x01, 0x03})));
        assertFalse(java.util.Arrays.equals(digest(state(), balances, new byte[] {0x01}),
                digest(state(), balances, null)));
    }

    @Test
    public void stateChangeChangesTheDigest() {
        Map<Bytes, BigInteger> balances = new LinkedHashMap<>();
        balances.put(ACCOUNT, BigInteger.valueOf(100));
        Map<byte[], byte[]> other = new LinkedHashMap<>();
        other.put(new byte[] {0x01, 0x02}, new byte[] {0x04});

        assertFalse(java.util.Arrays.equals(digest(state(), balances, new byte[] {0x01}),
                digest(other, balances, new byte[] {0x01})));
    }
}
