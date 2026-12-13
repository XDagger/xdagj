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

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;

/**
 * Hash and address derivation helpers used by the EVM.
 *
 * <p>Contract addresses follow the Ethereum {@code CREATE} rule:
 * {@code keccak256(rlp([sender, nonce]))[12:]}. {@code CREATE2} follows
 * {@code keccak256(0xff ++ sender ++ salt ++ keccak256(initCode))[12:]}.</p>
 *
 * <p>Note: the legacy XDAGJ EVM prototype used a non-standard {@code sender || nonce}
 * concatenation. XDAGJ never activated contracts on mainnet, so the standard and therefore
 * tooling-compatible derivation is used from the first activated block.</p>
 */
public final class HashUtils {

    private HashUtils() {
    }

    /**
     * Computes the address of a contract deployed with the Ethereum CREATE semantics.
     *
     * @param address 20-byte sender address
     * @param nonce   sender nonce
     * @return 20-byte contract address
     */
    public static byte[] calcNewAddress(byte[] address, long nonce) {
        // Ethereum encodes [sender, nonce] as an RLP list; rlpList() encodes each raw item.
        byte[] rawNonce = nonce == 0
                ? new byte[0]
                : stripLeadingZeroes(BigInteger.valueOf(nonce).toByteArray());
        Bytes encoded = Bytes.wrap(rlpList(Bytes.wrap(address), Bytes.wrap(rawNonce)));
        return keccak256(encoded).slice(12, 20).toArray();
    }

    /**
     * Computes a CREATE2 address.
     */
    public static Bytes calcSaltAddress(Bytes senderAddr, Bytes initCode, Bytes salt) {
        if (senderAddr.size() != 20) {
            throw new IllegalArgumentException("sender address must be 20 bytes");
        }
        MutableBytes data = MutableBytes.create(1 + senderAddr.size() + salt.size() + 32);
        data.set(0, (byte) 0xff);
        data.set(1, senderAddr);
        data.set(1 + senderAddr.size(), salt);
        data.set(1 + senderAddr.size() + salt.size(), keccak256(initCode));
        return sha3omit12(data);
    }

    /**
     * keccak256(input)[12:] -- the 20-byte address form of a hash.
     */
    public static Bytes sha3omit12(Bytes input) {
        Bytes32 hash = keccak256(input);
        return hash.slice(12);
    }

    public static Bytes32 keccak256(Bytes input) {
        return io.xdag.crypto.hash.HashUtils.keccak256(input);
    }

    public static byte[] keccak256(byte[] input) {
        return io.xdag.crypto.hash.HashUtils.keccak256(Bytes.wrap(input)).toArray();
    }

    public static Bytes32 hashTwice(Bytes input) {
        return io.xdag.crypto.hash.HashUtils.doubleSha256(input);
    }

    // ------------------------------------------------------------------
    // Minimal RLP encoder (only what address derivation needs)
    // ------------------------------------------------------------------

    static byte[] rlpInt(BigInteger value) {
        if (value.signum() < 0) {
            throw new IllegalArgumentException("negative integer");
        }
        if (value.signum() == 0) {
            return rlpBytes(Bytes.EMPTY);
        }
        return rlpBytes(Bytes.wrap(stripLeadingZeroes(value.toByteArray())));
    }

    private static byte[] stripLeadingZeroes(byte[] value) {
        int i = 0;
        while (i < value.length - 1 && value[i] == 0) {
            i++;
        }
        if (i == 0) {
            return value;
        }
        byte[] out = new byte[value.length - i];
        System.arraycopy(value, i, out, 0, out.length);
        return out;
    }

    static byte[] rlpBytes(Bytes value) {
        int size = value.size();
        if (size == 1 && (value.get(0) & 0xff) < 0x80) {
            return new byte[] {value.get(0)};
        }
        if (size <= 55) {
            byte[] out = new byte[1 + size];
            out[0] = (byte) (0x80 + size);
            System.arraycopy(value.toArray(), 0, out, 1, size);
            return out;
        }
        byte[] len = minimalBytes(size);
        byte[] out = new byte[1 + len.length + size];
        out[0] = (byte) (0xb7 + len.length);
        System.arraycopy(len, 0, out, 1, len.length);
        System.arraycopy(value.toArray(), 0, out, 1 + len.length, size);
        return out;
    }

    static byte[] rlpList(Bytes... items) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (Bytes item : items) {
            byte[] enc = rlpBytes(item);
            body.write(enc, 0, enc.length);
        }
        byte[] payload = body.toByteArray();
        if (payload.length <= 55) {
            byte[] out = new byte[1 + payload.length];
            out[0] = (byte) (0xc0 + payload.length);
            System.arraycopy(payload, 0, out, 1, payload.length);
            return out;
        }
        byte[] len = minimalBytes(payload.length);
        byte[] out = new byte[1 + len.length + payload.length];
        out[0] = (byte) (0xf7 + len.length);
        System.arraycopy(len, 0, out, 1, len.length);
        System.arraycopy(payload, 0, out, 1 + len.length, payload.length);
        return out;
    }

    private static byte[] minimalBytes(int value) {
        return stripLeadingZeroes(BigInteger.valueOf(value).toByteArray());
    }
}
