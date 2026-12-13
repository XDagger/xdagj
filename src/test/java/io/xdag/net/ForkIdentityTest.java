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
package io.xdag.net;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ForkIdentityTest {

    @Test
    public void testEncodeDecodeRoundTrip() {
        String clientId = ForkIdentity.encode("xdagj/v1.0.0", 22596, 3_500_000L);
        assertTrue(clientId.startsWith("xdagj/v1.0.0+xrc."));
        assertArrayEquals(new long[] {22596, 3_500_000L}, ForkIdentity.decode(clientId));
        assertTrue(ForkIdentity.matches(clientId, 22596, 3_500_000L));
    }

    @Test
    public void testMismatchesAreRejected() {
        String clientId = ForkIdentity.encode("xdagj/v1.0.0", 22596, 3_500_000L);
        assertFalse(ForkIdentity.matches(clientId, 22596, 3_500_001L));
        assertFalse(ForkIdentity.matches(clientId, 22597, 3_500_000L));
    }

    @Test
    public void testMissingOrMalformedIdentity() {
        assertNull(ForkIdentity.decode("xdagj/v0.8.5"));
        assertNull(ForkIdentity.decode("xdagj/v1.0.0+xrc.not-a-number.5"));
        assertFalse(ForkIdentity.matches("xdagj/v0.8.5", 22596, 3_500_000L));
        assertNull(ForkIdentity.decode(null));
    }
}
