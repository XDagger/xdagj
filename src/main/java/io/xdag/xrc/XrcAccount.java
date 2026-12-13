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

import io.xdag.utils.SimpleDecoder;
import io.xdag.utils.SimpleEncoder;
import org.apache.tuweni.bytes.Bytes;

import java.io.ByteArrayOutputStream;

/**
 * A contract account: an execution nonce plus optional EVM bytecode. Storage rows and the XDAG
 * balance of the account live in separate key spaces.
 */
public final class XrcAccount {

    private long nonce;
    private byte[] code;

    public XrcAccount() {
        this(0, new byte[0]);
    }

    public XrcAccount(long nonce, byte[] code) {
        this.nonce = nonce;
        this.code = code == null ? new byte[0] : code;
    }

    public long getNonce() {
        return nonce;
    }

    public void setNonce(long nonce) {
        this.nonce = nonce;
    }

    public byte[] getCode() {
        return code;
    }

    public void setCode(byte[] code) {
        this.code = code == null ? new byte[0] : code;
    }

    public Bytes getCodeBytes() {
        return Bytes.wrap(code);
    }

    public boolean hasCode() {
        return code.length > 0;
    }

    public byte[] serialize() {
        SimpleEncoder encoder = new SimpleEncoder();
        encoder.writeLong(nonce);
        encoder.writeBytes(code);
        return encoder.toBytes();
    }

    public static XrcAccount deserialize(byte[] data) {
        if (data == null) {
            return null;
        }
        SimpleDecoder decoder = new SimpleDecoder(data);
        long nonce = decoder.readLong();
        byte[] code = decoder.readBytes();
        return new XrcAccount(nonce, code);
    }

    public XrcAccount copy() {
        return new XrcAccount(nonce, code.clone());
    }

    @Override
    public String toString() {
        return "XrcAccount{nonce=" + nonce + ", codeSize=" + code.length + '}';
    }

    /** Utility used by tests to join code fragments. */
    public static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.write(part, 0, part.length);
        }
        return out.toByteArray();
    }
}
