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

package io.xdag.utils;

import io.xdag.core.XAmount;
import io.xdag.evm.client.Repository;
import org.apache.tuweni.bytes.Bytes;

import java.math.BigInteger;

/**
 * Helpers shared by the EVM and the XRC layer.
 *
 * <p><strong>Value unit.</strong> The XRC layer keeps contract value in the native XDAG ledger
 * unit (a signed 64 bit integer where the integer part is shifted left by 32 bits and the low
 * 32 bits are the binary fraction of one XDAG). EVM {@code value}, {@code BALANCE} and transfer
 * amounts are expressed in that same unit so that no lossy decimal conversion happens on the
 * consensus path.</p>
 */
public final class EVMUtils {

    /** Number of native value units in one whole XDAG (2^32). */
    public static final BigInteger NATIVE_UNITS_PER_XDAG = BigInteger.ONE.shiftLeft(32);

    /** Nano XDAG per XDAG. */
    private static final BigInteger NANO_PER_XDAG = BigInteger.valueOf(1_000_000_000L);

    private EVMUtils() {
    }

    /**
     * Returns number of VM words required to hold data of size {@code size}.
     */
    public static long getSizeInWords(long size) {
        return size == 0 ? 0 : (size - 1) / 32 + 1;
    }

    /**
     * Moves {@code value} from {@code fromAddr} to {@code toAddr}.
     */
    public static void transfer(Repository repository, Bytes fromAddr, Bytes toAddr, BigInteger value) {
        if (value.signum() == 0) {
            return;
        }
        repository.addBalance(fromAddr, value.negate());
        repository.addBalance(toAddr, value);
    }

    /**
     * Converts an {@link XAmount} (nano XDAG precision) to native ledger units.
     *
     * <p>Only used at the boundary between the pre-existing XDAG ledger and the XRC layer, for
     * example when an address balance must be displayed. The consensus path works on native
     * units directly.</p>
     */
    public static BigInteger xAmountToNative(XAmount value) {
        long nano = Long.parseLong(value.toString());
        return BigInteger.valueOf(nano).multiply(NATIVE_UNITS_PER_XDAG).divide(NANO_PER_XDAG);
    }

    /**
     * Converts native ledger units to an {@link XAmount}.
     */
    public static XAmount nativeToXAmount(BigInteger nativeUnits) {
        if (nativeUnits.signum() < 0) {
            throw new IllegalArgumentException("negative amount: " + nativeUnits);
        }
        long nano = nativeUnits.multiply(NANO_PER_XDAG).divide(NATIVE_UNITS_PER_XDAG).longValueExact();
        return XAmount.of(nano);
    }

    /**
     * Legacy alias retained for code that still speaks in "wei" (the embedded EVM was originally
     * integrated with a wei based mapping). The native unit is the unit of account for XRC.
     */
    public static XAmount weiToXAmount(BigInteger value) {
        return nativeToXAmount(value);
    }

    /**
     * Legacy alias retained for code that still speaks in "wei".
     */
    public static BigInteger xAmountToWei(XAmount value) {
        return xAmountToNative(value);
    }

    public static BigInteger xAmountToWei(long nanoXDAG) {
        return BigInteger.valueOf(nanoXDAG).multiply(NATIVE_UNITS_PER_XDAG).divide(NANO_PER_XDAG);
    }
}
