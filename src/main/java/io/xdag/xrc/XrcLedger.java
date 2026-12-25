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

import io.xdag.db.AddressStore;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.units.bigints.UInt64;

import java.math.BigInteger;

/**
 * Exact bridge between EVM balances and the XDAG ledger.
 *
 * <p>Balances are kept in the native XDAG ledger unit (2^32 units per XDAG) so that moving value
 * inside the EVM never introduces a rounding error. This deliberately bypasses the legacy
 * {@code XAmount} decimal conversion which is only used for display purposes.</p>
 */
public class XrcLedger {

    public static final BigInteger MAX_BALANCE = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);

    private final AddressStore addressStore;

    public XrcLedger(AddressStore addressStore) {
        this.addressStore = addressStore;
    }

    /**
     * Returns the balance of a 20-byte address in native units.
     */
    public BigInteger getBalance(Bytes address20) {
        UInt64 raw = addressStore.getBalanceRaw(address20.toArray());
        if (raw == null) {
            return BigInteger.ZERO;
        }
        return new BigInteger(1, raw.toBytes().toArray());
    }

    /**
     * Sets the balance of a 20-byte address in native units.
     */
    public void setBalance(Bytes address20, BigInteger value) {
        if (value.signum() < 0) {
            throw new IllegalStateException("negative balance for " + address20.toHexString());
        }
        if (value.compareTo(MAX_BALANCE) > 0) {
            throw new IllegalStateException("balance overflow for " + address20.toHexString());
        }
        addressStore.setBalanceRaw(address20.toArray(), UInt64.fromBytes(Bytes.wrap(toUnsigned(value))));
    }

    /**
     * Whether an address has ever appeared in the ledger.
     */
    public boolean exists(Bytes address20) {
        return addressStore.getBalanceRaw(address20.toArray()) != null;
    }

    public long getNonce(Bytes address20) {
        UInt64 nonce = addressStore.getExecutedNonceNum(address20.toArray());
        return nonce == null ? 0 : nonce.toLong();
    }

    private static byte[] toUnsigned(BigInteger value) {
        byte[] raw = value.toByteArray();
        byte[] out = new byte[8];
        int copy = Math.min(8, raw.length);
        int srcPos = raw.length - copy;
        // skip a leading sign byte when present
        if (raw.length > 8 && raw[0] == 0) {
            srcPos = raw.length - 8;
        }
        System.arraycopy(raw, srcPos, out, 8 - copy, copy);
        return out;
    }
}
