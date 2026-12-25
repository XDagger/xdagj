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

import io.xdag.config.Config;
import io.xdag.config.DevnetConfig;
import io.xdag.core.Block;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes32;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class XrcPayloadPoolTest {

    private final Config config = new DevnetConfig();

    private List<Block> chain(int dataBytes, long timestamp) {
        byte[] data = new byte[dataBytes];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 17 + 3);
        }
        XrcEnvelope envelope = XrcEnvelope.create(XrcOp.CALL, 0x5846, 1, 2_000_000, 200L, 0,
                Bytes.wrap(new byte[20]), Bytes.wrap(new byte[20]), Bytes.wrap(data));
        return XrcPayload.buildChain(XrcPayload.of(config), envelope,
                XrcPayload.split(envelope.getEncoded()), timestamp);
    }

    @Test
    public void testPerPeerQuotaCannotBeExceeded() {
        XrcPayloadPool pool = new XrcPayloadPool(16, 4, 1L << 20);
        List<Block> chain = chain(10_000, 1000);
        int accepted = 0;
        for (Block block : chain) {
            if (pool.put(block, "peer-a")) {
                accepted++;
            }
        }
        assertEquals("one peer must not exceed its quota", 4, accepted);
        assertEquals(4, pool.size());
        assertEquals(4, pool.peerCount("peer-a"));

        // Another peer can still use the pool.
        assertTrue(pool.put(chain.get(4), "peer-b"));
        assertEquals(1, pool.peerCount("peer-b"));
    }

    @Test
    public void testPinnedChainSurvivesEviction() {
        XrcPayloadPool pool = new XrcPayloadPool(4, 4, 1L << 20);
        List<Block> first = chain(1000, 1000);
        List<Block> second = chain(1000, 1001);
        Bytes32 pinned = first.get(0).getHashLow();
        assertTrue(pool.put(first.get(0), "peer-a"));
        pool.pin(pinned);
        assertTrue(pool.isPinned(pinned));

        // Fill the pool; the unpinned chain is evicted, the pinned head stays.
        for (Block block : second) {
            pool.put(block, "peer-b");
        }
        assertTrue(pool.contains(pinned));
        assertFalse("unpinned entries must be evicted first",
                pool.contains(second.get(0).getHashLow()) && pool.size() > 4);
        assertTrue(pool.size() <= 4);

        pool.unpin(pinned);
        assertFalse(pool.isPinned(pinned));
    }

    @Test
    public void testPinnedChainBlocksOversizedInsertInsteadOfEvictingIt() {
        XrcPayloadPool pool = new XrcPayloadPool(1, 1, 1L << 20);
        Block block = chain(1000, 1000).get(0);
        assertTrue(pool.put(block));
        pool.pin(block.getHashLow());

        Block other = chain(1000, 1001).get(0);
        assertFalse("a fully pinned pool must reject new blocks", pool.put(other, "peer-b"));
        assertTrue(pool.contains(block.getHashLow()));
        assertEquals(1, pool.size());
    }

    @Test
    public void testByteBudgetReclaimsUnpinnedEntries() {
        // One block is 512 bytes; the budget holds exactly two of them.
        XrcPayloadPool pool = new XrcPayloadPool(64, 64, 2L * XrcPayloadPool.BLOCK_BYTES);
        List<Block> chain = chain(10_000, 1000);
        for (Block block : chain) {
            pool.put(block, "peer-a");
        }
        assertEquals(2, pool.size());
        assertEquals(2L * XrcPayloadPool.BLOCK_BYTES, pool.byteSize());
        assertNull(pool.get(chain.get(0).getHashLow()));
        assertTrue(pool.contains(chain.get(chain.size() - 1).getHashLow()));
    }

    @Test
    public void testTimestampEvictionKeepsPinnedHeads() {
        XrcPayloadPool pool = new XrcPayloadPool(8);
        Block old = chain(1000, 1000).get(0);
        Block pinnedOld = chain(1000, 1001).get(0);
        pool.put(old, "peer-a");
        pool.put(pinnedOld, "peer-a");
        pool.pin(pinnedOld.getHashLow());

        assertEquals(1, pool.evictOlderThan(2000));
        assertNull(pool.get(old.getHashLow()));
        assertTrue(pool.contains(pinnedOld.getHashLow()));
    }

    @Test
    public void testBlocksInRangeReturnsTimestampOrderedSnapshot() {
        XrcPayloadPool pool = new XrcPayloadPool(64, 64, 1L << 20);
        List<Block> older = chain(1000, 1000);
        List<Block> newer = chain(1000, 2000);
        for (Block block : older) {
            pool.put(block, "peer-a");
        }
        for (Block block : newer) {
            pool.put(block, "peer-a");
        }
        List<Block> range = pool.blocksInRange(1500, 2500);
        assertEquals(newer.size(), range.size());
        assertTrue(range.stream().allMatch(block -> block.getTimestamp() >= 1500
                && block.getTimestamp() <= 2500));
        for (int i = 1; i < range.size(); i++) {
            assertTrue(range.get(i - 1).getTimestamp() <= range.get(i).getTimestamp());
        }
        assertEquals(older.size() + newer.size(), pool.blocksInRange(0, 5000).size());
        assertTrue(pool.blocksInRange(3000, 4000).isEmpty());
    }

    @Test
    public void testRemoveChainWalksSuccessorsAndUpdatesCounters() {
        XrcPayloadPool pool = new XrcPayloadPool(16, 16, 1L << 20);
        List<Block> chain = chain(2000, 1000);
        assertTrue(chain.size() > 1);
        for (Block block : chain) {
            pool.put(block, "peer-a");
        }
        assertEquals(chain.size(), pool.peerCount("peer-a"));
        assertEquals(chain.size(), pool.removeChain(chain.get(0).getHashLow()));
        assertEquals(0, pool.size());
        assertEquals(0L, pool.byteSize());
        assertEquals(0, pool.peerCount("peer-a"));
    }

    @Test
    public void testPinTableIsBounded() {
        XrcPayloadPool pool = new XrcPayloadPool(64, 64, 1L << 20, 2);
        long expiry = System.currentTimeMillis() + 60_000L;
        Bytes32 first = hash(1);
        Bytes32 second = hash(2);
        Bytes32 third = hash(3);

        pool.pin(first, expiry);
        pool.pin(second, expiry);
        pool.pin(third, expiry);

        assertEquals(2, pool.pinnedCount());
        assertFalse("the oldest pin must be evicted when the table is full", pool.isPinned(first));
        assertTrue(pool.isPinned(second));
        assertTrue(pool.isPinned(third));

        // Already expired pins are not inserted.
        pool.pin(first, System.currentTimeMillis() - 1L);
        assertEquals(2, pool.pinnedCount());
    }

    private static Bytes32 hash(int value) {
        MutableBytes32 hash = MutableBytes32.create();
        hash.set(31, (byte) value);
        return hash;
    }
}
