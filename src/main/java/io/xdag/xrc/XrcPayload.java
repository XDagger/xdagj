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

import io.xdag.config.Config;
import io.xdag.core.Address;
import io.xdag.core.Block;
import io.xdag.core.XAmount;
import io.xdag.core.XdagBlock;
import io.xdag.core.XdagField;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes32;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.function.Function;

/**
 * Encoding and decoding of XRC payload blocks.
 *
 * <p>A payload block is an ordinary 512-byte XDAG block:</p>
 * <pre>
 *   field 0        transport magic, XDAG type nibbles, timestamp, chunk metadata
 *   fields 1..13   416 bytes of envelope payload
 *   field 14       reference to the next payload block of the chain (absent on the tail)
 *   field 15       unused (zero)
 * </pre>
 *
 * <p>Payload blocks form a <em>chain</em>: the transaction block references only the head of the
 * chain, and each payload block references its successor. This keeps the transaction block within
 * the 16-field limit regardless of the contract size. The successor is referenced as a regular
 * zero-value block link, which legacy nodes already understand and store; the payload bytes are
 * typed {@code XDAG_FIELD_RESERVE6} (0x0F), a field type they ignore.</p>
 *
 * <p>Timestamps decrease along the chain (head has the largest timestamp) because XDAG requires
 * a referenced block to be older than its referrer.</p>
 */
public final class XrcPayload {

    private static final byte[] DATA_BLOCK_MAGIC = XrcConstants.DATA_BLOCK_MAGIC;
    private static final int PAYLOAD_FIELD_START = 1;
    private static final int PAYLOAD_FIELD_COUNT = 13;
    private static final int NEXT_FIELD = 14;
    private static final int META_OFFSET = 24;
    private static final int CHUNK_INDEX_OFFSET = META_OFFSET + 2;
    private static final int CHUNK_COUNT_OFFSET = META_OFFSET + 4;
    private static final int OP_OFFSET = META_OFFSET + 1;
    private static final int PAYLOAD_OFFSET = 32;

    private XrcPayload() {
    }

    /**
     * Splits serialized envelope bytes into payload chunks.
     */
    public static List<byte[]> split(byte[] envelope) {
        List<byte[]> chunks = new ArrayList<>();
        for (int offset = 0; offset < envelope.length; offset += XrcConstants.CHUNK_BYTES) {
            byte[] chunk = new byte[XrcConstants.CHUNK_BYTES];
            int len = Math.min(XrcConstants.CHUNK_BYTES, envelope.length - offset);
            System.arraycopy(envelope, offset, chunk, 0, len);
            chunks.add(chunk);
        }
        if (chunks.isEmpty()) {
            chunks.add(new byte[XrcConstants.CHUNK_BYTES]);
        }
        return chunks;
    }

    /**
     * Builds the raw 512-byte payload block of one chunk.
     *
     * @param headerType network specific header field type (mainnet HEAD, testnet HEAD_TEST)
     * @param timestamp  block timestamp in XDAG format (seconds), must be older than the referrer
     * @param next       hash low of the following payload block, or {@code null} for the tail
     */
    public static byte[] buildRawChunk(XrcFieldTypeProvider headerType, XrcEnvelope envelope, int chunkIndex,
                                       int chunkCount, long timestamp, byte[] chunk, Bytes32 next) {
        if (chunk.length != XrcConstants.CHUNK_BYTES) {
            throw new IllegalArgumentException("chunk must be " + XrcConstants.CHUNK_BYTES + " bytes");
        }
        if (chunkIndex < 0 || chunkIndex >= chunkCount || chunkCount > XrcConstants.MAX_PAYLOAD_CHUNKS) {
            throw new IllegalArgumentException("invalid chunk index " + chunkIndex + "/" + chunkCount);
        }
        byte[] raw = new byte[512];
        // transport word: magic
        System.arraycopy(DATA_BLOCK_MAGIC, 0, raw, 0, 8);

        // type nibbles: field 0 = header, fields 1..13 = RESERVE6 payload, field 14 = OUT if a
        // successor is referenced, field 15 = NONCE (unused zero field)
        long typeMask = headerType.getHeaderType().asByte() & 0xfL;
        for (int i = PAYLOAD_FIELD_START; i <= PAYLOAD_FIELD_COUNT; i++) {
            typeMask |= (long) (XdagField.FieldType.XDAG_FIELD_RESERVE6.asByte() & 0xf) << (i * 4);
        }
        if (next != null) {
            typeMask &= ~(0xfL << (NEXT_FIELD * 4));
            typeMask |= (long) (XdagField.FieldType.XDAG_FIELD_OUT.asByte() & 0xf) << (NEXT_FIELD * 4);
        }
        // field 15 stays 0 (XDAG_FIELD_NONCE)
        ByteBuffer typeBuffer = ByteBuffer.allocate(8);
        typeBuffer.order(ByteOrder.LITTLE_ENDIAN);
        typeBuffer.putLong(typeMask);
        System.arraycopy(typeBuffer.array(), 0, raw, 8, 8);

        // timestamp word (little endian, like every other XDAG block header)
        ByteBuffer timeBuffer = ByteBuffer.allocate(8);
        timeBuffer.order(ByteOrder.LITTLE_ENDIAN);
        timeBuffer.putLong(timestamp);
        System.arraycopy(timeBuffer.array(), 0, raw, 16, 8);

        // metadata word (big endian for readability in block explorers)
        raw[META_OFFSET] = XrcConstants.VERSION;
        raw[OP_OFFSET] = envelope.getOp().getCode();
        raw[CHUNK_INDEX_OFFSET] = (byte) ((chunkIndex >>> 8) & 0xff);
        raw[CHUNK_INDEX_OFFSET + 1] = (byte) (chunkIndex & 0xff);
        raw[CHUNK_COUNT_OFFSET] = (byte) ((chunkCount >>> 8) & 0xff);
        raw[CHUNK_COUNT_OFFSET + 1] = (byte) (chunkCount & 0xff);

        System.arraycopy(chunk, 0, raw, PAYLOAD_OFFSET, XrcConstants.CHUNK_BYTES);

        if (next != null) {
            // A block reference field is stored reversed in the raw 512 byte block. Zeroing the
            // first 8 bytes of the hash low means the reference amount is zero.
            byte[] reversed = next.toArray();
            reverse(reversed);
            System.arraycopy(reversed, 0, raw, NEXT_FIELD * 32, 32);
        }
        return raw;
    }

    private static void reverse(byte[] data) {
        for (int i = 0, j = data.length - 1; i < j; i++, j--) {
            byte tmp = data[i];
            data[i] = data[j];
            data[j] = tmp;
        }
    }

    /**
     * Wraps raw bytes into a {@link Block}.
     */
    public static Block toBlock(byte[] raw) {
        return new Block(new XdagBlock(raw));
    }

    /**
     * Returns whether a block carries XRC payload data.
     */
    public static boolean isPayloadBlock(Block block) {
        if (block == null || block.getXdagBlock() == null) {
            return false;
        }
        byte[] data = block.getXdagBlock().getData().toArray();
        if (data.length != 512) {
            return false;
        }
        for (int i = 0; i < DATA_BLOCK_MAGIC.length; i++) {
            if (data[i] != DATA_BLOCK_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Reads the chunk metadata of a payload block.
     */
    public static ChunkMeta readMeta(Block block) {
        byte[] data = block.getXdagBlock().getData().toArray();
        ByteBuffer buffer = ByteBuffer.wrap(data, META_OFFSET, 8);
        byte version = buffer.get();
        byte op = buffer.get();
        int chunkIndex = buffer.getShort() & 0xffff;
        int chunkCount = buffer.getShort() & 0xffff;
        return new ChunkMeta(version, op, chunkIndex, chunkCount);
    }

    /**
     * Extracts the payload bytes of a payload block.
     */
    public static byte[] readChunk(Block block) {
        byte[] data = block.getXdagBlock().getData().toArray();
        byte[] chunk = new byte[XrcConstants.CHUNK_BYTES];
        System.arraycopy(data, PAYLOAD_OFFSET, chunk, 0, XrcConstants.CHUNK_BYTES);
        return chunk;
    }

    /**
     * Returns the hash low of the successor payload block, or {@code null} for the tail.
     */
    public static Bytes32 readNext(Block block) {
        XdagField field = block.getXdagBlock().getField(NEXT_FIELD);
        if (field == null || field.getType() != XdagField.FieldType.XDAG_FIELD_OUT) {
            return null;
        }
        Address address = new Address(field, false);
        return address.getAddress();
    }

    /**
     * Returns all zero-value block references of a transaction block. In XRC v1 there must be
     * exactly one: the head of the payload chain.
     */
    public static List<Address> collectPayloadRefs(Block txBlock) {
        List<Address> refs = new ArrayList<>();
        for (Address output : txBlock.getOutputs()) {
            if (!output.getIsAddress() && output.getType() == XdagField.FieldType.XDAG_FIELD_OUT
                    && output.getAmount().isZero()) {
                refs.add(output);
            }
        }
        return refs;
    }

    /**
     * Rebuilds the envelope bytes by walking the payload chain referenced by a transaction.
     *
     * @throws XrcValidationException when chunks are missing, duplicated or inconsistent
     */
    public static byte[] reassemble(Block txBlock, Function<Bytes32, Block> blockLookup, XrcRemark remark)
            throws XrcValidationException {
        List<Address> refs = collectPayloadRefs(txBlock);
        int expected = remark.getChunkCount();
        if (expected <= 0 || expected > XrcConstants.MAX_PAYLOAD_CHUNKS) {
            throw new XrcValidationException("invalid chunk count in remark: " + expected);
        }
        if (refs.size() != 1) {
            throw new XrcValidationException("an XRC transaction must reference exactly one payload chain head, found "
                    + refs.size());
        }
        byte[][] chunks = new byte[expected][];
        Bytes32 next = refs.get(0).getAddress();
        for (int i = 0; i < expected; i++) {
            Block payload = blockLookup.apply(next);
            if (payload == null) {
                throw new XrcValidationException("payload block not found: " + next.toHexString(), next);
            }
            if (!isPayloadBlock(payload)) {
                throw new XrcValidationException("reference is not an XRC payload block: "
                        + payload.getHashLow().toHexString());
            }
            ChunkMeta meta = readMeta(payload);
            if (meta.version != XrcConstants.VERSION) {
                throw new XrcValidationException("unsupported payload version: " + meta.version);
            }
            if (meta.op != remark.getOp().getCode()) {
                throw new XrcValidationException("payload operation does not match remark");
            }
            if (meta.chunkCount != expected) {
                throw new XrcValidationException("payload chunk count mismatch");
            }
            if (meta.chunkIndex != i) {
                throw new XrcValidationException("payload chain out of order: expected chunk " + i
                        + ", found " + meta.chunkIndex);
            }
            chunks[i] = readChunk(payload);
            if (i < expected - 1) {
                next = readNext(payload);
                if (next == null) {
                    throw new XrcValidationException("payload chain ends at chunk " + i + " of " + expected);
                }
            }
        }
        byte[] payload = new byte[expected * XrcConstants.CHUNK_BYTES];
        for (int i = 0; i < expected; i++) {
            System.arraycopy(chunks[i], 0, payload, i * XrcConstants.CHUNK_BYTES, XrcConstants.CHUNK_BYTES);
        }
        return payload;
    }

    /**
     * Number of chunks needed for an envelope.
     */
    public static int chunkCount(XrcEnvelope envelope) {
        int len = envelope.getEncoded().length;
        return (len + XrcConstants.CHUNK_BYTES - 1) / XrcConstants.CHUNK_BYTES;
    }

    /** Convenience interface so callers do not have to depend on the full Config. */
    public interface XrcFieldTypeProvider {
        XdagField.FieldType getHeaderType();
    }

    public static XrcFieldTypeProvider of(Config config) {
        return config::getXdagFieldHeader;
    }

    /** Metadata stored in the header word of a payload block. */
    public static final class ChunkMeta {
        public final byte version;
        public final byte op;
        public final int chunkIndex;
        public final int chunkCount;

        ChunkMeta(byte version, byte op, int chunkIndex, int chunkCount) {
            this.version = version;
            this.op = op;
            this.chunkIndex = chunkIndex;
            this.chunkCount = chunkCount;
        }
    }

    /**
     * Orders payload blocks by chunk index (used by tests and tooling).
     */
    public static List<Block> sortByChunkIndex(List<Block> blocks) {
        List<Block> copy = new ArrayList<>(blocks);
        copy.sort((a, b) -> Integer.compare(readMeta(a).chunkIndex, readMeta(b).chunkIndex));
        return copy;
    }

    /**
     * Builds a complete payload chain in head-to-tail order.
     *
     * @param timestamp timestamp of the transaction block; the head gets {@code timestamp - 1}
     *                  and every successor one second less
     * @return blocks ordered by chunk index (index 0 is the head referenced by the transaction)
     */
    public static List<Block> buildChain(XrcFieldTypeProvider headerType, XrcEnvelope envelope,
                                         List<byte[]> chunks, long timestamp) {
        List<Block> blocks = new LinkedList<>();
        Bytes32 next = null;
        for (int i = chunks.size() - 1; i >= 0; i--) {
            long chunkTimestamp = timestamp - 1 - i;
            byte[] raw = buildRawChunk(headerType, envelope, i, chunks.size(), chunkTimestamp, chunks.get(i), next);
            Block block = toBlock(raw);
            blocks.addFirst(block);
            next = block.getHashLow();
        }
        return blocks;
    }

    /**
     * Empty zero-value reference, used by tests.
     */
    public static Address zeroRef(Bytes32 hashLow) {
        return new Address(hashLow, XdagField.FieldType.XDAG_FIELD_OUT, XAmount.ZERO, false);
    }

    /**
     * Returns the payload capacity in bytes for a chunk count.
     */
    public static int capacity(int chunkCount) {
        return chunkCount * XrcConstants.CHUNK_BYTES;
    }

    /**
     * Helper for tests: a 32-byte zero hash low.
     */
    public static Bytes32 zeroHashLow() {
        return MutableBytes32.create();
    }
}
