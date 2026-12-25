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
import io.xdag.config.DevnetConfig;
import io.xdag.core.Address;
import io.xdag.core.Block;
import io.xdag.core.XAmount;
import io.xdag.core.XdagField;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class XrcPayloadTest {

    private final Config config = new DevnetConfig();

    private XrcEnvelope sampleEnvelope() {
        byte[] data = new byte[1000];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 31);
        }
        return XrcEnvelope.create(XrcOp.CREATE, 0x5846, 1, 2_000_000, 200L, 0,
                Bytes.wrap(new byte[20]), Bytes.EMPTY, Bytes.wrap(data));
    }

    @Test
    public void testChunkingAndBlockEncoding() {
        XrcEnvelope envelope = sampleEnvelope();
        List<byte[]> chunks = XrcPayload.split(envelope.getEncoded());
        // 80 byte header + 1000 bytes of data = 1080 bytes; 1080 / 416 = 3 chunks
        assertEquals(3, chunks.size());
        assertEquals(XrcConstants.CHUNK_BYTES, chunks.get(0).length);

        Bytes32 next = XrcPayload.zeroHashLow();
        byte[] raw = XrcPayload.buildRawChunk(XrcPayload.of(config), envelope, 1, chunks.size(), 1234567,
                chunks.get(1), next);
        assertEquals(512, raw.length);

        Block block = XrcPayload.toBlock(raw);
        assertTrue(XrcPayload.isPayloadBlock(block));
        assertEquals(1234567, block.getTimestamp());
        // the payload block carries one zero-value reference to its successor
        assertTrue(block.getInputs().isEmpty());
        assertEquals(1, block.getOutputs().size());
        assertEquals(XdagField.FieldType.XDAG_FIELD_OUT, block.getOutputs().get(0).getType());
        assertTrue(block.getOutputs().get(0).getAmount().isZero());
        // and the raw 512 bytes survive re-parsing (required for sync / storage)
        assertArrayEquals(raw, block.getXdagBlock().getData().toArray());

        XrcPayload.ChunkMeta meta = XrcPayload.readMeta(block);
        assertEquals(1, meta.chunkIndex);
        assertEquals(3, meta.chunkCount);
        assertEquals(XrcOp.CREATE.getCode(), meta.op);
        assertArrayEquals(chunks.get(1), XrcPayload.readChunk(block));
        assertEquals(next, XrcPayload.readNext(block));

        // type nibbles: field 0 header, fields 1..13 payload, field 14 link, field 15 unused
        assertEquals(config.getXdagFieldHeader(), XdagField.FieldType.fromByte(block.getXdagBlock().getMsgCode(0)));
        for (int i = 1; i <= 13; i++) {
            assertEquals(XdagField.FieldType.XDAG_FIELD_RESERVE6,
                    XdagField.FieldType.fromByte(block.getXdagBlock().getMsgCode(i)));
        }
        assertEquals(XdagField.FieldType.XDAG_FIELD_OUT,
                XdagField.FieldType.fromByte(block.getXdagBlock().getMsgCode(14)));
        assertEquals(XdagField.FieldType.XDAG_FIELD_NONCE,
                XdagField.FieldType.fromByte(block.getXdagBlock().getMsgCode(15)));

        // a tail block has no successor reference
        Block tail = XrcPayload.toBlock(XrcPayload.buildRawChunk(XrcPayload.of(config), envelope, 2,
                chunks.size(), 1234568, chunks.get(2), null));
        assertTrue(tail.getOutputs().isEmpty());
        assertNull(XrcPayload.readNext(tail));
    }

    @Test
    public void testReassembly() throws Exception {
        XrcEnvelope envelope = sampleEnvelope();
        List<byte[]> chunks = XrcPayload.split(envelope.getEncoded());
        List<Block> chain = XrcPayload.buildChain(XrcPayload.of(config), envelope, chunks, 5000);
        Map<Bytes32, Block> lookup = new HashMap<>();
        for (Block block : chain) {
            lookup.put(block.getHashLow(), block);
        }
        // a fake transaction block that references the head of the chain
        List<Address> refs = new ArrayList<>();
        refs.add(new Address(chain.get(0).getHashLow(), XdagField.FieldType.XDAG_FIELD_OUT, XAmount.ZERO, false));
        Block tx = new Block(config, 5001, refs, null, false, null, null, -1, XAmount.ZERO, null);
        tx.getInfo().setRemark(remarkBytes(envelope, chunks.size()));

        XrcRemark remark = XrcRemark.parse(tx.getInfo().getRemark());
        byte[] payload = XrcPayload.reassemble(tx, lookup::get, remark);
        XrcEnvelope decoded = XrcEnvelope.decode(payload);
        assertArrayEquals(envelope.getEncoded(), decoded.getEncoded());
    }

    @Test
    public void testRejectsBrokenChain() throws Exception {
        XrcEnvelope envelope = sampleEnvelope();
        List<byte[]> chunks = XrcPayload.split(envelope.getEncoded());
        List<Block> chain = XrcPayload.buildChain(XrcPayload.of(config), envelope, chunks, 5000);
        Map<Bytes32, Block> lookup = new HashMap<>();
        for (Block block : chain) {
            lookup.put(block.getHashLow(), block);
        }
        // break the link: remove the second chunk from the lookup
        lookup.remove(chain.get(1).getHashLow());

        List<Address> refs = new ArrayList<>();
        refs.add(new Address(chain.get(0).getHashLow(), XdagField.FieldType.XDAG_FIELD_OUT, XAmount.ZERO, false));
        Block tx = new Block(config, 5001, refs, null, false, null, null, -1, XAmount.ZERO, null);
        tx.getInfo().setRemark(remarkBytes(envelope, chunks.size()));
        try {
            XrcPayload.reassemble(tx, lookup::get, XrcRemark.parse(tx.getInfo().getRemark()));
            fail("broken payload chain must be rejected");
        } catch (XrcValidationException expected) {
            assertTrue(expected.getMessage().contains("not found"));
        }
    }

    @Test
    public void testRejectsMultipleChainHeads() throws Exception {
        XrcEnvelope envelope = sampleEnvelope();
        List<byte[]> chunks = XrcPayload.split(envelope.getEncoded());
        List<Block> chain = XrcPayload.buildChain(XrcPayload.of(config), envelope, chunks, 5000);
        Map<Bytes32, Block> lookup = new HashMap<>();
        for (Block block : chain) {
            lookup.put(block.getHashLow(), block);
        }
        List<Address> refs = new ArrayList<>();
        refs.add(new Address(chain.get(0).getHashLow(), XdagField.FieldType.XDAG_FIELD_OUT, XAmount.ZERO, false));
        refs.add(new Address(chain.get(1).getHashLow(), XdagField.FieldType.XDAG_FIELD_OUT, XAmount.ZERO, false));
        Block tx = new Block(config, 5001, refs, null, false, null, null, -1, XAmount.ZERO, null);
        tx.getInfo().setRemark(remarkBytes(envelope, chunks.size()));
        try {
            XrcPayload.reassemble(tx, lookup::get, XrcRemark.parse(tx.getInfo().getRemark()));
            fail("a transaction with more than one payload head must be rejected");
        } catch (XrcValidationException expected) {
            assertTrue(expected.getMessage().contains("exactly one"));
        }
    }

    @Test
    public void testOrdinaryBlockIsNotPayloadBlock() {
        Block ordinary = new Block(config, 1000, null, null, false, null, null, -1, XAmount.ZERO, null);
        assertFalse(XrcPayload.isPayloadBlock(ordinary));
    }

    @Test
    public void testDeployEnvelopeFitsWithinBlockBudget() {
        // the bundled ERC20 creation code is ~6.4 KB: it needs 16 chained payload blocks out of 64
        int erc20Size = 6426;
        XrcEnvelope envelope = XrcEnvelope.create(XrcOp.CREATE, 0x5846, 1, 2_000_000, 200L, 0,
                Bytes.wrap(new byte[20]), Bytes.EMPTY, Bytes.wrap(new byte[erc20Size]));
        int chunks = XrcPayload.chunkCount(envelope);
        assertTrue("expected <= 64 chunks, got " + chunks, chunks <= XrcConstants.MAX_PAYLOAD_CHUNKS);
        assertEquals(16, chunks);
        assertEquals(erc20Size + XrcConstants.ENVELOPE_HEADER_BYTES, envelope.getEncoded().length);
        assertTrue(XrcPayload.capacity(chunks) >= envelope.getEncoded().length);
    }

    private static byte[] remarkBytes(XrcEnvelope envelope, int chunkCount) {
        XrcRemark remark = XrcRemark.fromEnvelope(envelope, chunkCount);
        byte[] bytes = new byte[32];
        System.arraycopy(XrcConstants.REMARK_MAGIC, 0, bytes, 0, 4);
        bytes[4] = remark.getVersion();
        bytes[5] = remark.getOp().getCode();
        bytes[6] = (byte) ((chunkCount >>> 8) & 0xff);
        bytes[7] = (byte) (chunkCount & 0xff);
        System.arraycopy(remark.getHash(), 0, bytes, 8, remark.getHash().length);
        return bytes;
    }
}
