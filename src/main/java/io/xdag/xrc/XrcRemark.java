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

import org.apache.tuweni.bytes.Bytes32;

import java.util.Arrays;

/**
 * The 32-byte {@code REMARK} payload of an XRC transaction block.
 *
 * <pre>
 *   [0..4)   'X' 'R' 'C' '1'
 *   [4]      envelope version
 *   [5]      operation (1 = CREATE, 2 = CALL)
 *   [6..8)   payload chunk count (big-endian)
 *   [8..32)  first 24 bytes of the envelope keccak256 hash
 * </pre>
 *
 * <p>A remark that does not start with the magic is an ordinary XDAG remark and is ignored by
 * the XRC layer.</p>
 */
public final class XrcRemark {

    private final byte version;
    private final XrcOp op;
    private final int chunkCount;
    private final byte[] hash;

    private XrcRemark(byte version, XrcOp op, int chunkCount, byte[] hash) {
        this.version = version;
        this.op = op;
        this.chunkCount = chunkCount;
        this.hash = hash;
    }

    /**
     * Returns {@code null} when the remark is not an XRC remark.
     */
    public static XrcRemark parse(byte[] remark) {
        if (remark == null || remark.length != 32) {
            return null;
        }
        for (int i = 0; i < XrcConstants.REMARK_MAGIC.length; i++) {
            if (remark[i] != XrcConstants.REMARK_MAGIC[i]) {
                return null;
            }
        }
        XrcOp op = XrcOp.of(remark[5]);
        int chunkCount = ((remark[6] & 0xff) << 8) | (remark[7] & 0xff);
        byte[] hash = Arrays.copyOfRange(remark, 8, 32);
        return new XrcRemark(remark[4], op, chunkCount, hash);
    }

    public static XrcRemark fromEnvelope(XrcEnvelope envelope, int chunkCount) {
        byte[] remark = new byte[32];
        System.arraycopy(XrcConstants.REMARK_MAGIC, 0, remark, 0, 4);
        remark[4] = XrcConstants.VERSION;
        remark[5] = envelope.getOp().getCode();
        remark[6] = (byte) ((chunkCount >>> 8) & 0xff);
        remark[7] = (byte) (chunkCount & 0xff);
        System.arraycopy(envelope.getHash().toArray(), 0, remark, 8, XrcConstants.REMARK_HASH_BYTES);
        return new XrcRemark(XrcConstants.VERSION, envelope.getOp(), chunkCount,
                Arrays.copyOfRange(remark, 8, 32));
    }

    public boolean matches(Bytes32 envelopeHash) {
        byte[] full = envelopeHash.toArray();
        return Arrays.equals(hash, Arrays.copyOfRange(full, 0, XrcConstants.REMARK_HASH_BYTES));
    }

    public byte getVersion() {
        return version;
    }

    public XrcOp getOp() {
        return op;
    }

    public int getChunkCount() {
        return chunkCount;
    }

    public byte[] getHash() {
        return Arrays.copyOf(hash, hash.length);
    }
}
