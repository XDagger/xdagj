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

import io.xdag.core.Block;
import org.apache.tuweni.bytes.Bytes32;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded, in-memory buffer for XRC payload blocks.
 *
 * <p>Payload blocks are not signed and are not yet bound to a paid transaction when they are
 * relayed. Persisting every payload block would let an attacker grow the block store and the P2P
 * relay traffic for free. Payload blocks therefore stay in this small LRU pool until a valid XRC
 * transaction referencing the chain is connected; only then are they promoted to the block store.
 * Nodes still serve buffered payloads to peers that request them by hash, which keeps the normal
 * payload-before-transaction propagation working.</p>
 */
public final class XrcPayloadPool {

    /** Enough for 128 maximum-size (64 chunk) chains, about 4 MB of raw blocks. */
    public static final int DEFAULT_CAPACITY = 8192;

    private final int capacity;
    private final LinkedHashMap<Bytes32, Block> blocks;

    public XrcPayloadPool() {
        this(DEFAULT_CAPACITY);
    }

    public XrcPayloadPool(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.capacity = capacity;
        this.blocks = new LinkedHashMap<>(capacity, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Bytes32, Block> eldest) {
                return size() > XrcPayloadPool.this.capacity;
            }
        };
    }

    public synchronized boolean put(Block block) {
        if (block == null) {
            return false;
        }
        Bytes32 key = block.getHashLow();
        Block previous = blocks.put(key, block);
        return previous == null;
    }

    public synchronized Block get(Bytes32 hashLow) {
        return hashLow == null ? null : blocks.get(hashLow);
    }

    public synchronized boolean contains(Bytes32 hashLow) {
        return hashLow != null && blocks.containsKey(hashLow);
    }

    public synchronized Block remove(Bytes32 hashLow) {
        return hashLow == null ? null : blocks.remove(hashLow);
    }

    public synchronized int size() {
        return blocks.size();
    }

    /**
     * Drops the oldest buffered payloads. Used when a node switches networks or clears its pool.
     */
    public synchronized void clear() {
        blocks.clear();
    }

    /**
     * Removes payload blocks older than {@code oldestTimestamp} (XDAG time units).
     */
    public synchronized int evictOlderThan(long oldestTimestamp) {
        int removed = 0;
        Iterator<Map.Entry<Bytes32, Block>> iterator = blocks.entrySet().iterator();
        while (iterator.hasNext()) {
            Block block = iterator.next().getValue();
            if (block.getTimestamp() < oldestTimestamp) {
                iterator.remove();
                removed++;
            }
        }
        return removed;
    }
}
