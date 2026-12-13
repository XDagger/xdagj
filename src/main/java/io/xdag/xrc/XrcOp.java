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

/**
 * The two contract operations supported by XRC v1.
 */
public enum XrcOp {
    /** Deploy a new contract; the envelope {@code data} is the init code. */
    CREATE(XrcConstants.OP_CREATE),
    /** Call an existing contract; the envelope {@code data} is the ABI encoded calldata. */
    CALL(XrcConstants.OP_CALL);

    private final byte code;

    XrcOp(byte code) {
        this.code = code;
    }

    public byte getCode() {
        return code;
    }

    public static XrcOp of(byte code) {
        for (XrcOp op : values()) {
            if (op.code == code) {
                return op;
            }
        }
        return null;
    }
}
