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

import org.apache.tuweni.bytes.Bytes;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class XrcBlockContextTest {

    private XrcBlockContext context() {
        return new XrcBlockContext(1, XrcConstants.INITIAL_BASE_FEE, XrcConstants.BLOCK_GAS_LIMIT,
                Bytes.wrap(new byte[20]));
    }

    private static Bytes sender(byte seed) {
        byte[] raw = new byte[20];
        raw[0] = seed;
        return Bytes.wrap(raw);
    }

    @Test
    public void testPerAddressPayloadLimit() {
        XrcBlockContext context = context();
        Bytes sender = sender((byte) 1);
        assertTrue(context.canFitPayload(sender, XrcConstants.MAX_PAYLOAD_CHUNKS_PER_ADDRESS));
        context.addPayloadChunks(sender, XrcConstants.MAX_PAYLOAD_CHUNKS_PER_ADDRESS);
        assertEquals(XrcConstants.MAX_PAYLOAD_CHUNKS_PER_ADDRESS, context.getPayloadChunksUsed());
        assertFalse("one sender must not exceed the per-address payload budget",
                context.canFitPayload(sender, 1));
        assertTrue("another sender still has budget", context.canFitPayload(sender((byte) 2), 1));
    }

    @Test
    public void testPerBlockPayloadLimitSpansSenders() {
        XrcBlockContext context = context();
        int perSender = XrcConstants.MAX_PAYLOAD_CHUNKS_PER_ADDRESS;
        int added = 0;
        byte seed = 1;
        while (added + perSender <= XrcConstants.MAX_PAYLOAD_CHUNKS_PER_BLOCK) {
            Bytes sender = sender(seed++);
            assertTrue(context.canFitPayload(sender, perSender));
            context.addPayloadChunks(sender, perSender);
            added += perSender;
        }
        assertEquals(XrcConstants.MAX_PAYLOAD_CHUNKS_PER_BLOCK, added);
        assertEquals(added, context.getPayloadChunksUsed());
        assertFalse("the block payload budget is exhausted",
                context.canFitPayload(sender((byte) 99), 1));
        assertThrows(IllegalStateException.class,
                () -> context.addPayloadChunks(sender((byte) 99), 1));
    }

    @Test
    public void testZeroChunksNeverConsumeBudget() {
        XrcBlockContext context = context();
        assertTrue(context.canFitPayload(sender((byte) 1), 0));
        context.addPayloadChunks(sender((byte) 1), 0);
        assertEquals(0, context.getPayloadChunksUsed());
    }
}
