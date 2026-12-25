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

/**
 * Raised when an XRC envelope, payload block or transaction is malformed.
 */
public class XrcValidationException extends Exception {

    private final Bytes32 missingRef;

    public XrcValidationException(String message) {
        this(message, (Bytes32) null);
    }

    public XrcValidationException(String message, Bytes32 missingRef) {
        super(message);
        this.missingRef = missingRef;
    }

    public XrcValidationException(String message, Throwable cause) {
        super(message, cause);
        this.missingRef = null;
    }

    /**
     * Hash of the payload block that is not available yet, or {@code null} when the failure is
     * not caused by a missing block.
     */
    public Bytes32 getMissingRef() {
        return missingRef;
    }
}
