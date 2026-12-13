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

import io.xdag.utils.HashUtils;
import org.apache.tuweni.bytes.Bytes;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class XrcEnvelopeTest {

    private static final int CHAIN_ID = 0x5846;
    private static final Bytes SENDER = fill(20, 0x11);
    private static final Bytes CONTRACT = fill(20, 0x22);

    private static Bytes fill(int size, int value) {
        byte[] bytes = new byte[size];
        java.util.Arrays.fill(bytes, (byte) value);
        return Bytes.wrap(bytes);
    }

    @Test
    public void testRoundTripCall() throws Exception {
        Bytes data = Bytes.fromHexString("0xa9059cbb00000000000000000000000000000000000000000000000000000000000000ff");
        XrcEnvelope env = XrcEnvelope.create(XrcOp.CALL, CHAIN_ID, 7, 500_000, 200L, 1234, SENDER, CONTRACT, data);
        byte[] encoded = env.getEncoded();
        XrcEnvelope decoded = XrcEnvelope.decode(encoded);
        assertEquals(XrcOp.CALL, decoded.getOp());
        assertEquals(CHAIN_ID, decoded.getChainId());
        assertEquals(7, decoded.getNonce());
        assertEquals(500_000, decoded.getGasLimit());
        assertEquals(200, decoded.getGasPrice());
        assertEquals(1234, decoded.getValue());
        assertEquals(SENDER, decoded.getSender());
        assertEquals(CONTRACT, decoded.getTo());
        assertEquals(data, decoded.getData());
        assertArrayEquals(env.getHash().toArray(), decoded.getHash().toArray());
        assertArrayEquals(env.getHash().toArray(),
                HashUtils.keccak256(Bytes.wrap(encoded)).toArray());
    }

    @Test
    public void testRoundTripCreate() throws Exception {
        Bytes initCode = Bytes.fromHexString("0x600a600c600039600a6000f3602a60005260206000f3");
        XrcEnvelope env = XrcEnvelope.create(XrcOp.CREATE, CHAIN_ID, 1, 1_000_000, 200L, 0, SENDER, Bytes.EMPTY, initCode);
        XrcEnvelope decoded = XrcEnvelope.decode(env.getEncoded());
        assertEquals(XrcOp.CREATE, decoded.getOp());
        assertEquals(initCode, decoded.getData());
        assertEquals(20, decoded.getTo().size());
        assertEquals(0, decoded.getTo().toUnsignedBigInteger().signum());
    }

    @Test(expected = XrcValidationException.class)
    public void testRejectsWrongChainId() throws Exception {
        XrcEnvelope env = XrcEnvelope.create(XrcOp.CALL, CHAIN_ID + 1, 1, 100_000, 200L, 0, SENDER, CONTRACT, Bytes.EMPTY);
        env.validate(CHAIN_ID, 10_000_000);
    }

    @Test(expected = XrcValidationException.class)
    public void testRejectsZeroGasPrice() throws Exception {
        XrcEnvelope env = XrcEnvelope.create(XrcOp.CALL, CHAIN_ID, 1, 100_000, 0L, 0, SENDER, CONTRACT, Bytes.EMPTY);
        env.validate(CHAIN_ID, 10_000_000);
    }

    @Test(expected = XrcValidationException.class)
    public void testRejectsExcessiveGasPrice() throws Exception {
        XrcEnvelope env = XrcEnvelope.create(XrcOp.CALL, CHAIN_ID, 1, 100_000,
                XrcConstants.MAX_GAS_PRICE + 1, 0, SENDER, CONTRACT, Bytes.EMPTY);
        env.validate(CHAIN_ID, 10_000_000);
    }

    @Test(expected = XrcValidationException.class)
    public void testRejectsGasPriceBelowBaseFee() throws Exception {
        XrcEnvelope env = XrcEnvelope.create(XrcOp.CALL, CHAIN_ID, 1, 100_000, 199L, 0, SENDER, CONTRACT, Bytes.EMPTY);
        env.validateGasPrice(200L);
    }

    @Test(expected = XrcValidationException.class)
    public void testRejectsCreateWithDestination() throws Exception {
        XrcEnvelope env = XrcEnvelope.create(XrcOp.CREATE, CHAIN_ID, 1, 100_000, 200L, 0, SENDER, CONTRACT,
                Bytes.fromHexString("0x00"));
        env.validate(CHAIN_ID, 10_000_000);
    }

    @Test(expected = XrcValidationException.class)
    public void testRejectsCallWithoutDestination() throws Exception {
        XrcEnvelope env = XrcEnvelope.create(XrcOp.CALL, CHAIN_ID, 1, 100_000, 200L, 0, SENDER, Bytes.EMPTY, Bytes.EMPTY);
        env.validate(CHAIN_ID, 10_000_000);
    }

    @Test(expected = XrcValidationException.class)
    public void testRejectsZeroGasLimit() throws Exception {
        XrcEnvelope env = XrcEnvelope.create(XrcOp.CALL, CHAIN_ID, 1, 0, 200L, 0, SENDER, CONTRACT, Bytes.EMPTY);
        env.validate(CHAIN_ID, 10_000_000);
    }

    @Test
    public void testValidateAgainstTransaction() throws Exception {
        XrcEnvelope env = XrcEnvelope.create(XrcOp.CALL, CHAIN_ID, 9, 100_000, 200L, 0, SENDER, CONTRACT, Bytes.EMPTY);
        env.validateAgainst(9, SENDER);
        try {
            env.validateAgainst(10, SENDER);
            fail("nonce mismatch must be rejected");
        } catch (XrcValidationException expected) {
            // expected
        }
        try {
            env.validateAgainst(9, CONTRACT);
            fail("sender mismatch must be rejected");
        } catch (XrcValidationException expected) {
            // expected
        }
    }

    @Test
    public void testRemarkRoundTrip() throws Exception {
        XrcEnvelope env = XrcEnvelope.create(XrcOp.CALL, CHAIN_ID, 3, 100_000, 200L, 0, SENDER, CONTRACT,
                Bytes.fromHexString("0x12345678"));
        int chunks = XrcPayload.chunkCount(env);
        XrcRemark remark = XrcRemark.fromEnvelope(env, chunks);
        byte[] remarkBytes = remarkBytes(remark);

        XrcRemark parsed = XrcRemark.parse(remarkBytes);
        assertNotNull(parsed);
        assertEquals(XrcOp.CALL, parsed.getOp());
        assertEquals(chunks, parsed.getChunkCount());
        assertTrue(parsed.matches(env.getHash()));

        // an ordinary remark is not an XRC remark
        assertNull(XrcRemark.parse("hello".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertNull(XrcRemark.parse(null));

        // tampering with the commitment is detected
        remarkBytes[8] ^= 1;
        assertFalse(XrcRemark.parse(remarkBytes).matches(env.getHash()));
    }

    private static byte[] remarkBytes(XrcRemark remark) {
        byte[] bytes = new byte[32];
        System.arraycopy(XrcConstants.REMARK_MAGIC, 0, bytes, 0, 4);
        bytes[4] = remark.getVersion();
        bytes[5] = remark.getOp().getCode();
        bytes[6] = (byte) ((remark.getChunkCount() >>> 8) & 0xff);
        bytes[7] = (byte) (remark.getChunkCount() & 0xff);
        System.arraycopy(remark.getHash(), 0, bytes, 8, remark.getHash().length);
        return bytes;
    }
}
