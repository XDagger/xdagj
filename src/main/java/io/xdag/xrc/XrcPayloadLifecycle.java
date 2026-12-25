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
import io.xdag.db.BlockStore;
import io.xdag.utils.SimpleDecoder;
import io.xdag.utils.SimpleEncoder;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.tuweni.bytes.Bytes32;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Tracks promoted payload chains until the transaction that paid for them is applied by a main
 * block.
 *
 * <p>A payload chain is persisted together with its transaction block. If the transaction is
 * never included in the main chain (it lost the race, was replaced or its sender abandoned it),
 * the payload blocks would otherwise stay in the block store forever. This registry keeps the
 * association between a chain head and the transaction, counts how many transactions still
 * reference the chain (normally one) and lets the engine reclaim abandoned chains after
 * {@link XrcConstants#PAYLOAD_PENDING_RETENTION_BLOCKS} blocks.</p>
 *
 * <p>Chains that were applied by a main block are removed from the registry: their payload blocks
 * are permanent chain data needed to replay and synchronise the transaction, so they are never
 * garbage collected.</p>
 */
public final class XrcPayloadLifecycle {

    private static final Logger log = LoggerFactory.getLogger(XrcPayloadLifecycle.class);

    private final XrcContractStore store;

    public XrcPayloadLifecycle(XrcContractStore store) {
        this.store = store;
    }

    /**
     * Registers that {@code txHash} references the payload chain at {@code head}. Repeated
     * registrations for the same transaction are idempotent so crash recovery cannot inflate the
     * reference count.
     */
    public synchronized void retain(Bytes32 head, Bytes32 txHash, int chunkCount, long height) {
        if (head == null || txHash == null) {
            return;
        }
        Entry entry = get(head);
        if (entry == null) {
            entry = new Entry(txHash, Math.max(0, chunkCount), height, 1);
        } else if (!entry.txHash.equals(txHash)) {
            entry = new Entry(entry.txHash, Math.max(entry.chunkCount, chunkCount),
                    Math.min(entry.registeredHeight, height), entry.refCount + 1);
        }
        put(head, entry);
    }

    /**
     * Marks the chain as applied by a main block. The payload blocks become permanent chain data
     * and are removed from lifecycle tracking.
     */
    public synchronized void markApplied(Bytes32 head) {
        Entry entry = head == null ? null : get(head);
        if (entry == null) {
            return;
        }
        if (entry.refCount <= 1) {
            store.delete(XrcContractStore.payloadRefKey(head));
        } else {
            put(head, new Entry(entry.txHash, entry.chunkCount, entry.registeredHeight,
                    entry.refCount - 1));
        }
    }

    /**
     * Removes one reference without deleting payload blocks. Used when a transaction that paid for
     * a chain is dropped before it is applied.
     */
    public synchronized void release(Bytes32 head) {
        Entry entry = head == null ? null : get(head);
        if (entry == null) {
            return;
        }
        if (entry.refCount <= 1) {
            store.delete(XrcContractStore.payloadRefKey(head));
        } else {
            put(head, new Entry(entry.txHash, entry.chunkCount, entry.registeredHeight,
                    entry.refCount - 1));
        }
    }

    /**
     * Drops abandoned payload chains and returns the number of deleted payload blocks.
     *
     * <p>A chain is abandoned when it has been tracked for longer than the retention window and
     * its transaction block is no longer stored. If the transaction still exists the entry is
     * dropped from the registry but the payload blocks are kept: the transaction may still be
     * included and needs its data.</p>
     */
    public synchronized int sweep(BlockStore blockStore, long currentHeight) {
        List<Pair<byte[], byte[]>> rows = store.prefix(XrcContractStore.payloadRefPrefix());
        if (rows.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        for (Pair<byte[], byte[]> row : rows) {
            Entry entry = decode(row.getValue());
            if (entry == null || row.getKey().length != 1 + 32) {
                store.delete(row.getKey());
                continue;
            }
            if (currentHeight - entry.registeredHeight <= XrcConstants.PAYLOAD_PENDING_RETENTION_BLOCKS) {
                continue;
            }
            Bytes32 head = Bytes32.wrap(java.util.Arrays.copyOfRange(row.getKey(), 1, 33));
            if (entry.refCount > 0 && blockStore.hasBlock(entry.txHash)) {
                // The transaction is still known: keep its data, stop tracking it.
                store.delete(row.getKey());
                continue;
            }
            int removed = deleteChain(blockStore, head, entry.chunkCount);
            store.delete(row.getKey());
            if (removed > 0) {
                log.info("Reclaimed {} abandoned XRC payload blocks at height {} (tx {})",
                        removed, currentHeight, entry.txHash.toHexString());
            }
            deleted += removed;
        }
        return deleted;
    }

    /** Number of chains currently tracked (used by tests and diagnostics). */
    public synchronized int trackedChains() {
        return store.prefix(XrcContractStore.payloadRefPrefix()).size();
    }

    private int deleteChain(BlockStore blockStore, Bytes32 head, int chunkCount) {
        int removed = 0;
        Bytes32 next = head;
        for (int i = 0; i < Math.max(chunkCount, 1) && next != null; i++) {
            Block block = blockStore.getBlockByHash(next, true);
            if (block == null) {
                break;
            }
            Bytes32 successor = XrcPayload.readNext(block);
            if (blockStore.deletePayloadBlock(next)) {
                removed++;
            }
            next = successor;
        }
        return removed;
    }

    private Entry get(Bytes32 head) {
        return decode(store.get(XrcContractStore.payloadRefKey(head)));
    }

    private void put(Bytes32 head, Entry entry) {
        SimpleEncoder encoder = new SimpleEncoder();
        encoder.writeBytes(entry.txHash.toArray());
        encoder.writeInt(entry.chunkCount);
        encoder.writeLong(entry.registeredHeight);
        encoder.writeInt(entry.refCount);
        store.put(XrcContractStore.payloadRefKey(head), encoder.toBytes());
    }

    private static Entry decode(byte[] value) {
        if (value == null || value.length < 32 + 4 + 8 + 4) {
            return null;
        }
        try {
            SimpleDecoder decoder = new SimpleDecoder(value);
            byte[] txHash = decoder.readBytes();
            return new Entry(Bytes32.wrap(txHash), decoder.readInt(), decoder.readLong(),
                    decoder.readInt());
        } catch (Throwable t) {
            return null;
        }
    }

    /** One tracked chain; the head hash is the storage key. */
    private static final class Entry {
        private final Bytes32 txHash;
        private final int chunkCount;
        private final long registeredHeight;
        private final int refCount;

        private Entry(Bytes32 txHash, int chunkCount, long registeredHeight, int refCount) {
            this.txHash = txHash;
            this.chunkCount = chunkCount;
            this.registeredHeight = registeredHeight;
            this.refCount = refCount;
        }
    }
}
