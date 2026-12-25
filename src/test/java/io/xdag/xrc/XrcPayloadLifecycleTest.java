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

import io.xdag.config.DevnetConfig;
import io.xdag.core.Block;
import io.xdag.db.BlockStore;
import io.xdag.db.rocksdb.InMemoryKVSource;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class XrcPayloadLifecycleTest {

    private DevnetConfig config;
    private XrcContractStore store;
    private XrcPayloadLifecycle lifecycle;
    private BlockStore blockStore;

    @Before
    public void setUp() {
        config = new DevnetConfig();
        store = new XrcContractStore(new InMemoryKVSource());
        lifecycle = new XrcPayloadLifecycle(store);
        blockStore = Mockito.mock(BlockStore.class);
    }

    private List<Block> chain(int chunks, long timestamp) {
        byte[] data = new byte[chunks * XrcConstants.CHUNK_BYTES - 80];
        XrcEnvelope envelope = XrcEnvelope.create(XrcOp.CALL, 0x5846, 1, 2_000_000, 200L, 0,
                Bytes.wrap(new byte[20]), Bytes.wrap(new byte[20]), Bytes.wrap(data));
        List<byte[]> parts = XrcPayload.split(envelope.getEncoded());
        return XrcPayload.buildChain(XrcPayload.of(config), envelope, parts, timestamp);
    }

    private Bytes32 txHash(byte seed) {
        byte[] raw = new byte[32];
        raw[0] = seed;
        return Bytes32.wrap(raw);
    }

    @Test
    public void testRetainIsIdempotentForSameTransaction() {
        Bytes32 head = chain(2, 1000).get(0).getHashLow();
        lifecycle.retain(head, txHash((byte) 1), 2, 10);
        lifecycle.retain(head, txHash((byte) 1), 2, 11);
        assertEquals(1, lifecycle.trackedChains());

        // A second transaction referencing the same chain increases the reference count; the
        // chain then survives the release of the first transaction.
        lifecycle.retain(head, txHash((byte) 2), 2, 12);
        lifecycle.markApplied(head);
        assertEquals("one reference is still held by the second transaction", 1,
                lifecycle.trackedChains());
        lifecycle.release(head);
        assertEquals(0, lifecycle.trackedChains());
    }

    @Test
    public void testAppliedChainIsNoLongerTracked() {
        Bytes32 head = chain(2, 1000).get(0).getHashLow();
        lifecycle.retain(head, txHash((byte) 1), 2, 10);
        lifecycle.markApplied(head);
        assertEquals(0, lifecycle.trackedChains());
        assertNull(store.get(XrcContractStore.payloadRefKey(head)));
    }

    @Test
    public void testSweepKeepsChainWithinRetentionWindow() {
        Bytes32 head = chain(2, 1000).get(0).getHashLow();
        lifecycle.retain(head, txHash((byte) 1), 2, 10);
        when(blockStore.hasBlock(any())).thenReturn(false);
        assertEquals(0, lifecycle.sweep(blockStore, 10 + XrcConstants.PAYLOAD_PENDING_RETENTION_BLOCKS));
        assertEquals(1, lifecycle.trackedChains());
        verify(blockStore, never()).deletePayloadBlock(any());
    }

    @Test
    public void testSweepKeepsPayloadsOfTransactionStillStored() {
        Bytes32 head = chain(2, 1000).get(0).getHashLow();
        lifecycle.retain(head, txHash((byte) 1), 2, 10);
        when(blockStore.hasBlock(any())).thenReturn(true);
        assertEquals(0, lifecycle.sweep(blockStore,
                10 + XrcConstants.PAYLOAD_PENDING_RETENTION_BLOCKS + 1));
        assertEquals("the registry entry is dropped but the payloads are kept", 0,
                lifecycle.trackedChains());
        verify(blockStore, never()).deletePayloadBlock(any());
    }

    @Test
    public void testSweepReclaimsAbandonedChain() {
        List<Block> chain = chain(3, 1000);
        Map<Bytes32, Block> blocks = new HashMap<>();
        for (Block block : chain) {
            blocks.put(block.getHashLow(), block);
        }
        when(blockStore.hasBlock(any())).thenReturn(false);
        when(blockStore.getBlockByHash(any(), Mockito.eq(true)))
                .thenAnswer(invocation -> blocks.get(invocation.getArgument(0)));
        when(blockStore.deletePayloadBlock(any())).thenReturn(true);

        lifecycle.retain(chain.get(0).getHashLow(), txHash((byte) 1), chain.size(), 10);
        int removed = lifecycle.sweep(blockStore,
                10 + XrcConstants.PAYLOAD_PENDING_RETENTION_BLOCKS + 1);

        assertEquals(chain.size(), removed);
        verify(blockStore, Mockito.times(chain.size())).deletePayloadBlock(any());
        assertEquals(0, lifecycle.trackedChains());
    }
}
