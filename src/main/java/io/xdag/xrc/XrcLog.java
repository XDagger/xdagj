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

import io.xdag.utils.BytesUtils;
import org.apache.tuweni.bytes.Bytes;

import java.util.ArrayList;
import java.util.List;

/**
 * An EVM event log, persisted as part of a transaction receipt.
 */
public final class XrcLog {

    private final Bytes address;
    private final List<Bytes> topics;
    private final Bytes data;

    public XrcLog(Bytes address, List<Bytes> topics, Bytes data) {
        this.address = address;
        this.topics = topics == null ? new ArrayList<>() : topics;
        this.data = data == null ? Bytes.EMPTY : data;
    }

    public Bytes getAddress() {
        return address;
    }

    public List<Bytes> getTopics() {
        return topics;
    }

    public Bytes getData() {
        return data;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("XrcLog{address=").append(address.toHexString()).append(", topics=[");
        for (int i = 0; i < topics.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(BytesUtils.toHexString(topics.get(i).toArray()));
        }
        sb.append("], data=").append(data.toHexString()).append('}');
        return sb.toString();
    }
}
