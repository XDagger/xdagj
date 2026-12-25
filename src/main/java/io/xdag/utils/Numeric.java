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

import java.math.BigInteger;

/**
 * Small numeric helpers used by the embedded EVM and the XRC transaction layer.
 *
 * <p>The original XDAGJ EVM was based on an older utility class with the same name. Only the
 * functions that are actually required by the VM are kept here, implemented without external
 * dependencies.</p>
 */
public final class Numeric {

    private static final char[] HEX_CHAR_MAP = "0123456789abcdef".toCharArray();

    private Numeric() {
    }

    public static String cleanHexPrefix(String input) {
        return containsHexPrefix(input) ? input.substring(2) : input;
    }

    public static boolean containsHexPrefix(String input) {
        return input != null && input.length() > 1 && input.charAt(0) == '0' && input.charAt(1) == 'x';
    }

    public static BigInteger toBigInt(byte[] value) {
        return new BigInteger(1, value);
    }

    public static BigInteger toBigInt(byte[] value, int offset, int length) {
        byte[] copy = new byte[length];
        System.arraycopy(value, offset, copy, 0, length);
        return toBigInt(copy);
    }

    public static BigInteger toBigInt(String hexValue) {
        return new BigInteger(cleanHexPrefix(hexValue), 16);
    }

    public static BigInteger toBI(byte[] data) {
        return new BigInteger(1, data);
    }

    public static BigInteger toBI(long data) {
        return BigInteger.valueOf(data);
    }

    public static byte[] bigIntegerToBytes(BigInteger value, int numBytes) {
        byte[] src = value.toByteArray();
        boolean onlySignByte = src.length > 1 && src[0] == 0;
        int length = onlySignByte ? src.length - 1 : src.length;
        int srcPos = onlySignByte ? 1 : 0;
        if (length > numBytes) {
            throw new IllegalArgumentException("Value is too large for " + numBytes + " bytes");
        }
        byte[] dest = new byte[numBytes];
        System.arraycopy(src, srcPos, dest, numBytes - length, length);
        return dest;
    }

    public static byte[] bigIntegerToBytes32(BigInteger b) {
        return bigIntegerToBytes(b, 32);
    }

    public static String toHexString(byte[] input) {
        return toHexString(input, true);
    }

    public static String toHexString(byte[] input, boolean withPrefix) {
        StringBuilder sb = new StringBuilder(withPrefix ? 2 + input.length * 2 : input.length * 2);
        if (withPrefix) {
            sb.append("0x");
        }
        for (byte b : input) {
            sb.append(HEX_CHAR_MAP[(b & 0xff) >>> 4]);
            sb.append(HEX_CHAR_MAP[b & 0x0f]);
        }
        return sb.toString();
    }

    public static boolean isZero(BigInteger value) {
        return value.signum() == 0;
    }

    public static boolean isLessThan(BigInteger valueA, BigInteger valueB) {
        return valueA.compareTo(valueB) < 0;
    }

    public static boolean isCovers(BigInteger covers, BigInteger value) {
        return covers.compareTo(value) >= 0;
    }

    public static boolean isNotCovers(BigInteger covers, BigInteger value) {
        return covers.compareTo(value) < 0;
    }

    public static int addSafely(int a, int b) {
        long res = (long) a + b;
        return res > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) res;
    }
}
