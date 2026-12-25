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

import static org.junit.Assert.assertEquals;

public class XrcAddressTest {

    private static byte[] hex(String value) {
        String clean = value.startsWith("0x") ? value.substring(2) : value;
        byte[] out = new byte[clean.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    @Test
    public void testCreateAddressMatchesEthereumVector() {
        // Well-known Ethereum vector: sender 0x6ac7ea33f8831ea9dcc53393aaa88b25a785dbf0, nonce 0
        byte[] sender = hex("6ac7ea33f8831ea9dcc53393aaa88b25a785dbf0");
        byte[] expected = hex("cd234a471b72ba2f1ccf0a70fcaba648a5eecd8d");
        assertEquals(Bytes.wrap(expected), Bytes.wrap(HashUtils.calcNewAddress(sender, 0)));
    }

    @Test
    public void testCreateAddressChangesWithNonce() {
        byte[] sender = hex("6ac7ea33f8831ea9dcc53393aaa88b25a785dbf0");
        byte[] nonce0 = HashUtils.calcNewAddress(sender, 0);
        byte[] nonce1 = HashUtils.calcNewAddress(sender, 1);
        assertEquals(20, nonce0.length);
        XCTAssertNotEqual(nonce0, nonce1);
    }

    @Test
    public void testCreate2AddressIsDeterministic() {
        Bytes sender = Bytes.wrap(hex("6ac7ea33f8831ea9dcc53393aaa88b25a785dbf0"));
        Bytes initCode = Bytes.wrap(hex("600a600c600039600a6000f3602a60005260206000f3"));
        Bytes salt = Bytes.wrap(new byte[32]);
        Bytes a = HashUtils.calcSaltAddress(sender, initCode, salt);
        Bytes b = HashUtils.calcSaltAddress(sender, initCode, salt);
        assertEquals(a, b);
        assertEquals(20, a.size());
    }

    private static void XCTAssertNotEqual(byte[] a, byte[] b) {
        org.junit.Assert.assertNotEquals(Bytes.wrap(a), Bytes.wrap(b));
    }
}
