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

import java.util.HashMap;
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
 *
 * <p>The pool defends itself against a single hostile peer:</p>
 * <ul>
 *   <li>every entry remembers the peer that delivered it and each peer has a block quota, so one
 *       peer cannot fill the pool;</li>
 *   <li>the total number of buffered bytes is bounded as well, not only the number of blocks;</li>
 *   <li>payload chains referenced by a transaction the node already knows can be pinned for a
 *       limited time, and pinned entries are never evicted by unrelated traffic;</li>
 *   <li>timestamp eviction still reclaims chains that never get a transaction.</li>
 * </ul>
 */
public final class XrcPayloadPool {

    /** Enough for 128 maximum-size (64 chunk) chains, about 4 MB of raw blocks. */
    public static final int DEFAULT_CAPACITY = 8192;

    /** Default byte budget: 8 MB, twice the raw size of a full pool. */
    public static final long DEFAULT_MAX_BYTES = 8L << 20;

    /** Raw size of one XDAG block. */
    public static final int BLOCK_BYTES = 512;

    private static final long DEFAULT_PIN_MILLIS = 60_000L;

    /** Upper bound of the pin table so missing-payload requests cannot grow memory forever. */
    public static final int DEFAULT_MAX_PINS = 4096;

    private final int capacity;
    private final int perPeerLimit;
    private final long maxBytes;
    private final int maxPins;
    /** Access ordered so re-insertion and {@link #get} refresh the LRU position. */
    private final LinkedHashMap<Bytes32, Entry> blocks;
    /** Hash to the wall-clock time at which the pin expires. */
    private final Map<Bytes32, Long> pins;
    private final Map<String, Integer> peerCounts = new HashMap<>();
    private long totalBytes;

    public XrcPayloadPool() {
        this(DEFAULT_CAPACITY);
    }

    public XrcPayloadPool(int capacity) {
        this(capacity, Math.max(64, capacity / 8), DEFAULT_MAX_BYTES);
    }

    public XrcPayloadPool(int capacity, int perPeerLimit, long maxBytes) {
        this(capacity, perPeerLimit, maxBytes, DEFAULT_MAX_PINS);
    }

    public XrcPayloadPool(int capacity, int perPeerLimit, long maxBytes, int maxPins) {
        if (capacity <= 0 || perPeerLimit <= 0 || maxBytes <= 0 || maxPins <= 0) {
            throw new IllegalArgumentException("capacity, per-peer limit and byte budget must be positive");
        }
        this.capacity = capacity;
        this.perPeerLimit = Math.min(perPeerLimit, capacity);
        this.maxBytes = maxBytes;
        this.maxPins = maxPins;
        this.blocks = new LinkedHashMap<>(Math.min(capacity, 1024), 0.75f, true);
        this.pins = new LinkedHashMap<>();
    }

    /**
     * Buffers a payload block that was delivered by the local node or without a peer identity.
     */
    public synchronized boolean put(Block block) {
        return put(block, null);
    }

    /**
     * Buffers a payload block delivered by {@code peer}.
     *
     * @param peer identity of the delivering peer, or {@code null} when unknown
     * @return {@code false} when the block is already buffered, the peer exceeded its quota or the
     *         pool cannot make room without evicting pinned chains
     */
    public synchronized boolean put(Block block, String peer) {
        if (block == null) {
            return false;
        }
        Bytes32 key = block.getHashLow();
        Entry existing = blocks.get(key);
        if (existing != null) {
            return false;
        }
        String owner = peer == null ? "" : peer;
        int peerCount = peerCounts.getOrDefault(owner, 0);
        if (peerCount >= perPeerLimit) {
            return false;
        }
        Entry entry = new Entry(block, peer, BLOCK_BYTES);
        if (!evictUntilFits(entry.bytes)) {
            return false;
        }
        blocks.put(key, entry);
        totalBytes += entry.bytes;
        peerCounts.put(owner, peerCount + 1);
        return true;
    }

    public synchronized Block get(Bytes32 hashLow) {
        if (hashLow == null) {
            return null;
        }
        Entry entry = blocks.get(hashLow);
        return entry == null ? null : entry.block;
    }

    public synchronized boolean contains(Bytes32 hashLow) {
        return hashLow != null && blocks.containsKey(hashLow);
    }

    public synchronized Block remove(Bytes32 hashLow) {
        if (hashLow == null) {
            return null;
        }
        Entry removed = blocks.remove(hashLow);
        if (removed == null) {
            return null;
        }
        accountRemoval(removed);
        return removed.block;
    }

    /**
     * Pins the payload block (or a chain head that has not arrived yet) so that it survives LRU,
     * byte-budget and timestamp eviction for the default pin duration.
     */
    public synchronized void pin(Bytes32 hashLow) {
        pin(hashLow, System.currentTimeMillis() + DEFAULT_PIN_MILLIS);
    }

    /**
     * Pins the payload block until {@code expiresAtMillis}. Pins are advisory: they delay but do
     * not prevent TTL cleanup forever.
     */
    public synchronized void pin(Bytes32 hashLow, long expiresAtMillis) {
        if (hashLow == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (expiresAtMillis <= now) {
            pins.remove(hashLow);
            return;
        }
        purgeExpiredPins(now);
        if (pins.containsKey(hashLow)) {
            pins.put(hashLow, expiresAtMillis);
            return;
        }
        while (pins.size() >= maxPins) {
            Iterator<Map.Entry<Bytes32, Long>> iterator = pins.entrySet().iterator();
            if (!iterator.hasNext()) {
                break;
            }
            iterator.next();
            iterator.remove();
        }
        pins.put(hashLow, expiresAtMillis);
    }

    private void purgeExpiredPins(long now) {
        Iterator<Map.Entry<Bytes32, Long>> iterator = pins.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getValue() <= now) {
                iterator.remove();
            }
        }
    }

    public synchronized void unpin(Bytes32 hashLow) {
        if (hashLow != null) {
            pins.remove(hashLow);
        }
    }

    public synchronized boolean isPinned(Bytes32 hashLow) {
        if (hashLow == null) {
            return false;
        }
        Long expiresAt = pins.get(hashLow);
        if (expiresAt == null) {
            return false;
        }
        if (expiresAt <= System.currentTimeMillis()) {
            pins.remove(hashLow);
            return false;
        }
        return true;
    }

    /** Number of entries currently held in the bounded pin table. */
    public synchronized int pinnedCount() {
        purgeExpiredPins(System.currentTimeMillis());
        return pins.size();
    }

    public synchronized int size() {
        return blocks.size();
    }

    public synchronized long byteSize() {
        return totalBytes;
    }

    public synchronized int peerCount(String peer) {
        return peerCounts.getOrDefault(peer == null ? "" : peer, 0);
    }

    /**
     * Returns a snapshot of the buffered payload blocks whose timestamp is inside the range, in
     * timestamp order. Used to serve payloads that are not persisted yet to syncing peers.
     */
    public synchronized java.util.List<Block> blocksInRange(long startTimestamp, long endTimestamp) {
        java.util.List<Block> result = new java.util.ArrayList<>();
        for (Entry entry : blocks.values()) {
            long time = entry.block.getTimestamp();
            if (time >= startTimestamp && time <= endTimestamp) {
                result.add(entry.block);
            }
        }
        result.sort(java.util.Comparator.comparingLong(Block::getTimestamp));
        return result;
    }

    /**
     * Drops the oldest buffered payloads. Used when a node switches networks or clears its pool.
     */
    public synchronized void clear() {
        blocks.clear();
        pins.clear();
        peerCounts.clear();
        totalBytes = 0;
    }

    /**
     * Removes payload blocks older than {@code oldestTimestamp} (XDAG time units). Pinned chain
     * heads are kept; the pin itself expires after its deadline.
     */
    public synchronized int evictOlderThan(long oldestTimestamp) {
        int removed = 0;
        Iterator<Map.Entry<Bytes32, Entry>> iterator = blocks.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Bytes32, Entry> next = iterator.next();
            if (next.getValue().block.getTimestamp() < oldestTimestamp && !isPinned(next.getKey())) {
                iterator.remove();
                accountRemoval(next.getValue());
                removed++;
            }
        }
        return removed;
    }

    /**
     * Removes every buffered chunk of one payload chain. Used after a chain was promoted or when a
     * known transaction made its chunks obsolete.
     */
    public synchronized int removeChain(Bytes32 head) {
        int removed = 0;
        Bytes32 next = head;
        while (next != null) {
            Entry entry = blocks.remove(next);
            if (entry == null) {
                break;
            }
            accountRemoval(entry);
            removed++;
            next = XrcPayload.readNext(entry.block);
        }
        return removed;
    }

    /**
     * Evicts least-recently-used unpinned entries until {@code incoming} bytes fit into both the
     * block-count and byte budgets. Returns {@code false} if only pinned entries are left.
     */
    private boolean evictUntilFits(int incoming) {
        while (blocks.size() >= capacity || totalBytes + incoming > maxBytes) {
            Map.Entry<Bytes32, Entry> eldest = firstEvictable();
            if (eldest == null) {
                return false;
            }
            blocks.remove(eldest.getKey());
            accountRemoval(eldest.getValue());
        }
        return true;
    }

    private Map.Entry<Bytes32, Entry> firstEvictable() {
        for (Map.Entry<Bytes32, Entry> entry : blocks.entrySet()) {
            if (!isPinned(entry.getKey())) {
                return entry;
            }
        }
        return null;
    }

    private void accountRemoval(Entry entry) {
        totalBytes -= entry.bytes;
        String owner = entry.peer == null ? "" : entry.peer;
        int count = peerCounts.getOrDefault(owner, 0) - 1;
        if (count <= 0) {
            peerCounts.remove(owner);
        } else {
            peerCounts.put(owner, count);
        }
    }

    private static final class Entry {
        private final Block block;
        private final String peer;
        private final int bytes;

        private Entry(Block block, String peer, int bytes) {
            this.block = block;
            this.peer = peer;
            this.bytes = bytes;
        }
    }
}
