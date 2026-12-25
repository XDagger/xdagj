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

import io.xdag.utils.BytesUtils;
import io.xdag.utils.HashUtils;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * A deterministic, self-contained description of one contract operation.
 *
 * <p>An envelope is transported over the DAG in one or more payload blocks and is committed to
 * by the 32-byte {@code REMARK} field of the corresponding XDAG transaction block. The XDAG block
 * signature performs authentication: the signature covers the remark (hence the envelope hash),
 * and the block input address must equal {@link #getSender()}. Therefore the envelope itself does
 * not need a second signature, which keeps it compact.</p>
 *
 * <p>Encoding (all integers big-endian):</p>
 * <pre>
 *   offset size field
 *   0      1    version
 *   1      1    op
 *   2      2    chainId
 *   4      8    nonce          (must equal the transaction nonce)
 *   12     8    gasLimit
 *   20     8    gasPrice       (native units per gas, bid for block space)
 *   28     8    value          (native XDAG ledger units)
 *   36     20   sender
 *   56     20   to             (zero for CREATE)
 *   76     4    dataLength
 *   80     n    data           (init code for CREATE, calldata for CALL)
 * </pre>
 */
public final class XrcEnvelope {

    private final byte version;
    private final XrcOp op;
    private final int chainId;
    private final long nonce;
    private final long gasLimit;
    private final long gasPrice;
    private final long value;
    private final Bytes sender;
    private final Bytes to;
    private final Bytes data;
    private final byte[] encoded;
    private final Bytes32 hash;

    private XrcEnvelope(byte version, XrcOp op, int chainId, long nonce, long gasLimit, long gasPrice,
                        long value, Bytes sender, Bytes to, Bytes data) {
        this.version = version;
        this.op = op;
        this.chainId = chainId;
        this.nonce = nonce;
        this.gasLimit = gasLimit;
        this.gasPrice = gasPrice;
        this.value = value;
        this.sender = sender;
        this.to = to;
        this.data = data;
        this.encoded = encode();
        this.hash = HashUtils.keccak256(Bytes.wrap(encoded));
    }

    public static XrcEnvelope create(XrcOp op, int chainId, long nonce, long gasLimit, long gasPrice,
                                     long value, Bytes sender20, Bytes to20, Bytes data) {
        if (sender20 == null || sender20.size() != 20) {
            throw new IllegalArgumentException("sender must be 20 bytes");
        }
        Bytes to = to20 == null ? Bytes.EMPTY : to20;
        return new XrcEnvelope(XrcConstants.VERSION, op, chainId, nonce, gasLimit, gasPrice,
                value, sender20, to, data == null ? Bytes.EMPTY : data);
    }

    private byte[] encode() {
        int dataLen = data.size();
        ByteBuffer buffer = ByteBuffer.allocate(XrcConstants.ENVELOPE_HEADER_BYTES + dataLen);
        buffer.put(version);
        buffer.put(op.getCode());
        buffer.putShort((short) chainId);
        buffer.putLong(nonce);
        buffer.putLong(gasLimit);
        buffer.putLong(gasPrice);
        buffer.putLong(value);
        buffer.put(sender.toArray());
        byte[] toBytes = new byte[20];
        System.arraycopy(to.toArray(), 0, toBytes, 0, Math.min(20, to.size()));
        buffer.put(toBytes);
        buffer.putInt(dataLen);
        buffer.put(data.toArray());
        return buffer.array();
    }

    /**
     * Decodes an envelope from the reconstructed payload buffer.
     *
     * @param payload concatenated payload chunks (may contain trailing zero padding)
     */
    public static XrcEnvelope decode(byte[] payload) throws XrcValidationException {
        if (payload == null || payload.length < XrcConstants.ENVELOPE_HEADER_BYTES) {
            throw new XrcValidationException("envelope shorter than header");
        }
        ByteBuffer buffer = ByteBuffer.wrap(payload);
        byte version = buffer.get();
        byte opCode = buffer.get();
        XrcOp op = XrcOp.of(opCode);
        if (op == null) {
            throw new XrcValidationException("unknown XRC operation: " + (opCode & 0xff));
        }
        int chainId = buffer.getShort() & 0xffff;
        long nonce = buffer.getLong();
        long gasLimit = buffer.getLong();
        long gasPrice = buffer.getLong();
        long value = buffer.getLong();
        byte[] sender = new byte[20];
        buffer.get(sender);
        byte[] to = new byte[20];
        buffer.get(to);
        int dataLen = buffer.getInt();
        if (dataLen < 0 || XrcConstants.ENVELOPE_HEADER_BYTES + dataLen > payload.length) {
            throw new XrcValidationException("invalid envelope data length: " + dataLen);
        }
        if (XrcConstants.ENVELOPE_HEADER_BYTES + dataLen > XrcConstants.MAX_ENVELOPE_BYTES) {
            throw new XrcValidationException("envelope too large: " + (XrcConstants.ENVELOPE_HEADER_BYTES + dataLen));
        }
        byte[] data = new byte[dataLen];
        buffer.get(data);
        return new XrcEnvelope(version, op, chainId, nonce, gasLimit, gasPrice, value,
                Bytes.wrap(sender), Bytes.wrap(to), Bytes.wrap(data));
    }

    /**
     * Returns the canonical encoded bytes of this envelope.
     */
    public byte[] getEncoded() {
        byte[] copy = new byte[encoded.length];
        System.arraycopy(encoded, 0, copy, 0, encoded.length);
        return copy;
    }

    /**
     * Full 32-byte envelope hash (keccak256 of the encoded bytes).
     */
    public Bytes32 getHash() {
        return hash;
    }

    public byte getVersion() {
        return version;
    }

    public XrcOp getOp() {
        return op;
    }

    public int getChainId() {
        return chainId;
    }

    public long getNonce() {
        return nonce;
    }

    public long getGasLimit() {
        return gasLimit;
    }

    public long getGasPrice() {
        return gasPrice;
    }

    public long getValue() {
        return value;
    }

    public Bytes getSender() {
        return sender;
    }

    public Bytes getTo() {
        return to;
    }

    public Bytes getData() {
        return data;
    }

    /**
     * Basic, state independent validation.
     *
     * @param expectedChainId chain id of the running network
     * @param maxGasLimit     protocol gas ceiling
     */
    public void validate(int expectedChainId, long maxGasLimit) throws XrcValidationException {
        if (version != XrcConstants.VERSION) {
            throw new XrcValidationException("unsupported envelope version: " + version);
        }
        if (chainId != expectedChainId) {
            throw new XrcValidationException("wrong chain id: " + chainId + ", expected " + expectedChainId);
        }
        if (gasPrice <= 0) {
            throw new XrcValidationException("gas price must be positive: " + gasPrice);
        }
        if (gasPrice > XrcConstants.MAX_GAS_PRICE) {
            throw new XrcValidationException("gas price above the protocol maximum: " + gasPrice);
        }
        if (gasLimit <= 0) {
            throw new XrcValidationException("gas limit must be positive: " + gasLimit);
        }
        if (gasLimit > maxGasLimit) {
            throw new XrcValidationException("gas limit too high: " + gasLimit);
        }
        if (value < 0) {
            throw new XrcValidationException("negative value");
        }
        if (sender.size() != 20) {
            throw new XrcValidationException("sender must be 20 bytes");
        }
        if (op == XrcOp.CREATE) {
            if (!isZero(to)) {
                throw new XrcValidationException("CREATE must have an empty destination");
            }
            if (data.size() == 0) {
                throw new XrcValidationException("CREATE requires init code");
            }
        } else {
            if (isZero(to)) {
                throw new XrcValidationException("CALL requires a destination");
            }
        }
        if (data.size() + XrcConstants.ENVELOPE_HEADER_BYTES > XrcConstants.MAX_ENVELOPE_BYTES) {
            throw new XrcValidationException("payload too large");
        }
    }

    /**
     * Rejects a bid that is below the base fee of the main block that applies the transaction.
     */
    public void validateGasPrice(long baseFee) throws XrcValidationException {
        if (gasPrice < baseFee) {
            throw new XrcValidationException("gas price " + gasPrice + " is below the base fee " + baseFee);
        }
    }

    /**
     * Maximum amount of native value this transaction can spend on gas (gasLimit * gasPrice).
     */
    public BigInteger getMaxGasCost() {
        return BigInteger.valueOf(gasLimit).multiply(BigInteger.valueOf(gasPrice));
    }

    /**
     * Checks that this envelope describes the transaction it is attached to.
     */
    public void validateAgainst(long txNonce, Bytes inputAddress20) throws XrcValidationException {
        if (nonce != txNonce) {
            throw new XrcValidationException("envelope nonce " + nonce + " != transaction nonce " + txNonce);
        }
        if (!Arrays.equals(sender.toArray(), inputAddress20.toArray())) {
            throw new XrcValidationException("envelope sender does not match the transaction input");
        }
    }

    private static boolean isZero(Bytes value) {
        if (value.size() == 0) {
            return true;
        }
        byte[] array = value.toArray();
        for (byte b : array) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Parses a native value amount expressed as a decimal string or 0x-prefixed hex string.
     */
    public static BigInteger parseValue(String text) {
        if (text == null || text.isBlank()) {
            return BigInteger.ZERO;
        }
        String trimmed = text.trim();
        if (trimmed.startsWith("0x") || trimmed.startsWith("0X")) {
            return new BigInteger(trimmed.substring(2), 16);
        }
        return new BigInteger(trimmed);
    }

    @Override
    public String toString() {
        return "XrcEnvelope{" +
                "op=" + op +
                ", chainId=" + chainId +
                ", nonce=" + nonce +
                ", gasLimit=" + gasLimit +
                ", value=" + value +
                ", sender=" + BytesUtils.toHexString(sender.toArray()) +
                ", to=" + BytesUtils.toHexString(to.toArray()) +
                ", dataSize=" + data.size() +
                ", hash=" + hash.toHexString() +
                '}';
    }
}
