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
package io.xdag.evm.chainspec;

import io.xdag.crypto.hash.HashUtils;
import io.xdag.crypto.keys.PublicKey;
import io.xdag.crypto.keys.Signature;
import io.xdag.crypto.keys.Signer;
import io.xdag.evm.DataWord;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes32;

import java.math.BigInteger;

import static io.xdag.utils.BytesUtils.*;
import static io.xdag.utils.EVMUtils.getSizeInWords;
import static io.xdag.utils.Numeric.*;

public class BasePrecompiledContracts implements PrecompiledContracts {

    private static final ECRecover ecRecover = new ECRecover();
    private static final Sha256 sha256 = new Sha256();
    private static final Ripempd160 ripempd160 = new Ripempd160();
    private static final Identity identity = new Identity();
    private static final ModExp modExp = new ModExp();

    private static final DataWord ecRecoverAddr = DataWord.of(1);
    private static final DataWord sha256Addr = DataWord.of(2);
    private static final DataWord ripempd160Addr = DataWord.of(3);
    private static final DataWord identityAddr = DataWord.of(4);
    private static final DataWord modExpAddr = DataWord.of(5);

    @Override
    public PrecompiledContract getContractForAddress(DataWord address) {

        if (address.equals(ecRecoverAddr)) {
            return ecRecover;
        } else if (address.equals(sha256Addr)) {
            return sha256;
        } else if (address.equals(ripempd160Addr)) {
            return ripempd160;
        } else if (address.equals(identityAddr)) {
            return identity;
        } else if (address.equals(modExpAddr)) {
            return modExp;
        }

        return null;
    }

    public static byte[] encodeRes(byte[] w1, byte[] w2) {
        byte[] res = new byte[64];

        w1 = stripLeadingZeroes(w1);
        w2 = stripLeadingZeroes(w2);

        System.arraycopy(w1, 0, res, 32 - w1.length, w1.length);
        System.arraycopy(w2, 0, res, 64 - w2.length, w2.length);

        return res;
    }

    public static class Identity implements PrecompiledContract {

        public Identity() {
        }

        @Override
        public long getGasForData(Bytes data) {
            // gas charge for the execution:
            // minimum 1 and additional 1 for each 32 bytes word (round up)
            if (data == null)
                return 15;
            return 15 + getSizeInWords(data.size()) * 3;
        }

        @Override
        public Pair<Boolean, Bytes> execute(PrecompiledContractContext context) {
            return Pair.of(true, context.getInternalTransaction().getData());
        }
    }

    public static class Sha256 implements PrecompiledContract {
        @Override
        public long getGasForData(Bytes data) {
            // gas charge for the execution:
            // minimum 50 and additional 50 for each 32 bytes word (round up)
            if (data == null) {
                return 60;
            }

            return 60 + getSizeInWords(data.size()) * 12;
        }

        @Override
        public Pair<Boolean, Bytes> execute(PrecompiledContractContext context) {
            Bytes data = context.getInternalTransaction().getData();
            return Pair.of(true, HashUtils.sha256(data == null ? Bytes.EMPTY : data));
        }
    }

    public static class Ripempd160 implements PrecompiledContract {
        @Override
        public long getGasForData(Bytes data) {
            // gas charge for the execution:
            // minimum 50 and additional 50 for each 32 bytes word (round up)
            if (data == null) {
                return 600;
            }

            return 600 + getSizeInWords(data.size()) * 120;
        }

        @Override
        public Pair<Boolean, Bytes> execute(PrecompiledContractContext context) {
            Bytes data = context.getInternalTransaction().getData();
            Bytes result;
            if (data == null) {
                result = Bytes.wrap(HashUtils.ripemd160(Bytes.EMPTY));
            } else {
                result = Bytes.wrap(HashUtils.ripemd160(data));
            }

            return Pair.of(true, DataWord.of(result).getData());
        }
    }

    public static class ECRecover implements PrecompiledContract {

        private static final int INPUT_BYTES = 128;

        @Override
        public long getGasForData(Bytes data) {
            return 3000;
        }

        @Override
        public Pair<Boolean, Bytes> execute(PrecompiledContractContext context) {
            Bytes data = context.getInternalTransaction().getData();

            MutableBytes32 h = MutableBytes32.create();
            MutableBytes32 v = MutableBytes32.create();
            MutableBytes32 r = MutableBytes32.create();
            MutableBytes32 s = MutableBytes32.create();

            // Call data is right-padded with zeros, so short input is accepted but padded.
            byte[] padded = new byte[INPUT_BYTES];
            if (data != null) {
                System.arraycopy(data.toArray(), 0, padded, 0, Math.min(data.size(), INPUT_BYTES));
            }
            Bytes input = Bytes.wrap(padded);

            DataWord out = null;
            try {
                h.set(0, input.slice(0, 32));
                v.set(0, input.slice(32, 32));
                r.set(0, input.slice(64, 32));
                s.set(0, input.slice(96, 32));

                // EIP-155 style v: the upper 31 bytes must be zero and v must be 27 or 28.
                if (!validateV(v)) {
                    return Pair.of(true, Bytes.EMPTY);
                }
                int recId = v.get(31) & 0xff;
                if (recId != 27 && recId != 28) {
                    return Pair.of(true, Bytes.EMPTY);
                }
                Signature sig = Signature.create(r.toUnsignedBigInteger(), s.toUnsignedBigInteger(), (byte) (recId - 27));
                PublicKey publicKey = Signer.recoverPublicKey(Bytes32.wrap(h), sig);
                // Ethereum ecrecover returns keccak256(uncompressed pubkey without the 0x04 prefix)[12:].
                Bytes address = io.xdag.utils.HashUtils.sha3omit12(publicKey.toUncompressedBytes().slice(1));
                out = DataWord.of(address);
            } catch (RuntimeException any) {
                out = null;
            }

            return Pair.of(true, Bytes.wrap(out == null ? EMPTY_BYTE_ARRAY : out.getData().toArray()));
        }

        /**
         * Requires every byte of {@code v} except the last one to be zero.
         */
        private static boolean validateV(Bytes v) {
            for (int i = 0; i < v.size() - 1; i++) {
                if (v.get(i) != 0) {
                    return false;
                }
            }
            return true;
        }

    }

    /**
     * Computes modular exponentiation on big numbers
     *
     * format of data[] array: [length_of_BASE] [length_of_EXPONENT]
     * [length_of_MODULUS] [BASE] [EXPONENT] [MODULUS] where every length is a
     * 32-byte left-padded integer representing the number of bytes. Call data is
     * assumed to be infinitely right-padded with zero bytes.
     *
     * Returns an output as a byte array with the same length as the modulus
     */
    public static class ModExp implements PrecompiledContract {

        private static final BigInteger GQUAD_DIVISOR = BigInteger.valueOf(20);

        private static final int ARGS_OFFSET = 32 * 3; // addresses length part

        /**
         * Defensive bound on a declared operand length. An XRC payload is at most 26 KB, so any
         * declared operand longer than this is either zero padding or already unaffordable at the
         * block gas limit (base/modulus) or a deliberately oversized exponent. Treating it as an
         * unaffordable/empty operation prevents a multi-megabyte allocation from crafted call data.
         */
        private static final int MAX_DECLARED_LENGTH = 64 * 1024;

        @Override
        public long getGasForData(Bytes data) {
            byte[] input = data == null ? EMPTY_BYTE_ARRAY : data.toArray();

            int baseLen = parseLen(input, 0);
            int expLen = parseLen(input, 1);
            int modLen = parseLen(input, 2);

            // EIP-198: a zero base and a zero modulus produce an empty result at zero cost,
            // regardless of the declared exponent length.
            if (baseLen == 0 && modLen == 0) {
                return 0L;
            }
            if (baseLen > MAX_DECLARED_LENGTH || expLen > MAX_DECLARED_LENGTH
                    || modLen > MAX_DECLARED_LENGTH) {
                return Long.MAX_VALUE;
            }

            byte[] expHighBytes = parseBytes(input, addSafely(ARGS_OFFSET, baseLen), Math.min(expLen, 32));

            long multComplexity = getMultComplexity(Math.max(baseLen, modLen));
            long adjExpLen = getAdjustedExponentLength(expHighBytes, expLen);

            // use big numbers to stay safe in case of overflow
            BigInteger gas = BigInteger.valueOf(multComplexity)
                    .multiply(BigInteger.valueOf(Math.max(adjExpLen, 1)))
                    .divide(GQUAD_DIVISOR);

            return isLessThan(gas, BigInteger.valueOf(Long.MAX_VALUE)) ? gas.longValue() : Long.MAX_VALUE;
        }

        @Override
        public Pair<Boolean, Bytes> execute(PrecompiledContractContext context) {
            Bytes data = context.getInternalTransaction().getData();
            if (data == null) {
                return Pair.of(true, Bytes.EMPTY);
            }

            byte[] input = data.toArray();
            int baseLen = parseLen(input, 0);
            int expLen = parseLen(input, 1);
            int modLen = parseLen(input, 2);

            if (baseLen == 0 && modLen == 0) {
                return Pair.of(true, Bytes.EMPTY);
            }
            if (baseLen > MAX_DECLARED_LENGTH || expLen > MAX_DECLARED_LENGTH
                    || modLen > MAX_DECLARED_LENGTH) {
                return Pair.of(true, Bytes.EMPTY);
            }

            BigInteger base = parseArg(input, ARGS_OFFSET, baseLen);
            BigInteger exp = parseArg(input, addSafely(ARGS_OFFSET, baseLen), expLen);
            BigInteger mod = parseArg(input, addSafely(addSafely(ARGS_OFFSET, baseLen), expLen), modLen);

            // check if modulus is zero
            if (isZero(mod))
                return Pair.of(true, Bytes.wrap(new byte[modLen])); // should keep length of the result

            byte[] res = stripLeadingZeroes(base.modPow(exp, mod).toByteArray());

            // adjust result to the same length as the modulus has
            if (res.length < modLen) {

                byte[] adjRes = new byte[modLen];

                System.arraycopy(res, 0, adjRes, modLen - res.length, res.length);
                return Pair.of(true, Bytes.wrap(adjRes));

            } else {
                return Pair.of(true, Bytes.wrap(res));
            }
        }

        private long getMultComplexity(long x) {
            long x2 = x * x;

            if (x <= 64)
                return x2;
            if (x <= 1024)
                return x2 / 4 + 96 * x - 3072;

            return x2 / 16 + 480 * x - 199680;
        }

        private long getAdjustedExponentLength(byte[] expHighBytes, long expLen) {
            int leadingZeros = numberOfLeadingZeros(expHighBytes);
            int highestBit = 8 * expHighBytes.length - leadingZeros;

            // set index basement to zero
            if (highestBit > 0)
                highestBit--;

            if (expLen <= 32) {
                return highestBit;
            } else {
                return 8L * (expLen - 32L) + highestBit;
            }
        }

        private int parseLen(byte[] data, int idx) {
            Bytes bytes = Bytes.wrap(parseBytes(data, 32 * idx, 32));
            return DataWord.of(bytes).intValueSafe();
        }

        private BigInteger parseArg(byte[] data, int offset, int len) {
            Bytes bytes = Bytes.wrap(parseBytes(data, offset, len));
            return bytesToBigInteger(bytes.toArray());
        }
    }
}

