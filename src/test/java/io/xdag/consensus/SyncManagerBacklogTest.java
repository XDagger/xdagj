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

package io.xdag.consensus;

import io.xdag.Kernel;
import io.xdag.Network;
import io.xdag.config.DevnetConfig;
import io.xdag.core.Block;
import io.xdag.core.Blockchain;
import io.xdag.core.BlockWrapper;
import io.xdag.core.ImportResult;
import io.xdag.core.XdagStats;
import io.xdag.net.Peer;
import io.xdag.core.XAmount;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

import java.util.ArrayDeque;
import java.util.Deque;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.when;

/**
 * Bounds of the NO_PARENT backlog: per-hash queues, per-peer quotas and the nwaitsync counter.
 */
public class SyncManagerBacklogTest {

    private static final int BLOCKS = 200;

    private SyncManager syncManager;
    private XdagStats stats;
    private Blockchain blockchain;
    private DevnetConfig config;
    private Deque<BlockWrapper> blocks;

    @Before
    public void setUp() {
        config = new DevnetConfig();
        stats = new XdagStats();
        blockchain = Mockito.mock(Blockchain.class);
        when(blockchain.getXdagStats()).thenReturn(stats);
        when(blockchain.tryToConnect(org.mockito.ArgumentMatchers.any(Block.class),
                org.mockito.ArgumentMatchers.any())).thenReturn(ImportResult.EXIST);
        Kernel kernel = Mockito.mock(Kernel.class);
        when(kernel.getBlockchain()).thenReturn(blockchain);
        when(kernel.getConfig()).thenReturn(config);

        syncManager = new SyncManager(kernel);
        blocks = new ArrayDeque<>();
        for (int i = 0; i < BLOCKS; i++) {
            blocks.add(new BlockWrapper(block(i), 3, peer("10.0.0.1"), false));
        }
    }

    private Block block(int seed) {
        return new Block(config, 1000 + seed, java.util.List.of(), null, false, null, null,
                -1, XAmount.ZERO, null);
    }

    private static Bytes32 parent(int seed) {
        byte[] raw = new byte[32];
        raw[0] = (byte) seed;
        raw[1] = (byte) (seed >> 8);
        return Bytes32.wrap(raw);
    }

    private static Peer peer(String ip) {
        return new Peer(Network.DEVNET, (short) 1, "peer", ip, 10001, "client",
                new String[] {"SMART_CONTRACT"}, 0, false, "tag");
    }

    @Test
    public void testPerHashQueueIsBounded() {
        Bytes32 missingParent = parent(1);
        int accepted = 0;
        for (BlockWrapper wrapper : blocks) {
            if (syncManager.syncPushBlock(wrapper, missingParent)) {
                accepted++;
            }
        }
        // The queue stops growing after MAX_QUEUE_PER_HASH blocks.
        assertEquals(SyncManager.MAX_QUEUE_PER_HASH, accepted);
        assertEquals(accepted, stats.nwaitsync);
        assertEquals(SyncManager.MAX_QUEUE_PER_HASH,
                syncManager.getSyncMap().get(missingParent).size());
        assertTrue(syncManager.getSyncMap().get(missingParent).stream()
                .allMatch(wrapper -> wrapper.getRemotePeer() != null));
    }

    @Test
    public void testPerPeerPendingLimit() {
        // 128 parents with 64 queued children = 8192 pending blocks, the per-peer limit.
        int accepted = 0;
        for (int parent = 0; accepted < SyncManager.MAX_PENDING_PER_PEER + 1 && parent < 1024; parent++) {
            Bytes32 missingParent = parent(parent);
            for (BlockWrapper wrapper : blocks) {
                if (syncManager.syncPushBlock(wrapper, missingParent)) {
                    accepted++;
                }
            }
        }
        assertEquals(SyncManager.MAX_PENDING_PER_PEER, accepted);
        assertEquals(accepted, syncManager.getPendingCount("10.0.0.1:10001"));
        assertEquals(accepted, stats.nwaitsync);
    }

    @Test
    public void testPopReleasesPendingAccounting() {
        Block parent = blocks.peek().getBlock();
        for (BlockWrapper wrapper : blocks) {
            syncManager.syncPushBlock(wrapper, parent.getHashLow());
        }
        syncManager.syncPopBlock(new BlockWrapper(parent, 3, peer("10.0.0.1"), false));

        assertEquals(0, stats.nwaitsync);
        assertEquals(0, syncManager.getPendingCount("10.0.0.1:10001"));
        assertTrue(syncManager.getSyncMap().isEmpty());
    }
}
