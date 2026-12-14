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
package io.xdag.db.rocksdb;

import io.xdag.Kernel;
import io.xdag.core.Block;
import io.xdag.core.BlockInfo;
import io.xdag.core.Blockchain;
import io.xdag.db.AddressStore;
import io.xdag.xrc.XrcConstants;
import io.xdag.xrc.XrcEngine;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes32;
import org.apache.tuweni.units.bigints.UInt64;
import org.junit.Before;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Miner-side packing: the sum of the gas limits of the packed XRC transactions must stay inside
 * the block gas limit, and transactions that do not fit must remain queued for the next block.
 */
public class MinerGasPackingTest {

    private Kernel kernel;
    private AddressStore addressStore;
    private Blockchain blockchain;
    private XrcEngine engine;
    private OrphanBlockStoreImpl store;
    private final Map<Bytes32, Block> blocks = new HashMap<>();
    private final Map<Bytes32, Long> gasLimits = new HashMap<>();

    @Before
    public void setUp() {
        kernel = mock(Kernel.class);
        addressStore = mock(AddressStore.class);
        blockchain = mock(Blockchain.class);
        engine = mock(XrcEngine.class);

        when(kernel.getAddressStore()).thenReturn(addressStore);
        when(kernel.getBlockchain()).thenReturn(blockchain);
        when(kernel.getXrcEngine()).thenReturn(engine);
        when(addressStore.getExecutedNonceNum(any())).thenReturn(UInt64.ZERO);
        when(engine.isEnabled()).thenReturn(true);
        when(engine.isXrcTransaction(any())).thenReturn(true);
        when(blockchain.getBlockByHash(any(Bytes32.class), eq(false)))
                .thenAnswer(invocation -> blocks.get(invocation.getArgument(0)));
        when(engine.gasLimitOf(any(Block.class)))
                .thenAnswer(invocation -> gasLimits.getOrDefault(
                        ((Block) invocation.getArgument(0)).getHashLow(), 0L));

        store = new OrphanBlockStoreImpl(mock(io.xdag.db.rocksdb.KVSource.class), kernel);
    }

    private OrphanBlockStoreImpl.OrphanMeta orphanMeta(int index, long gasLimit, long fee,
                                                      int sender, int payloadChunks) {
        byte[] raw = new byte[32];
        raw[31] = (byte) (index + 1);
        MutableBytes32 hash = MutableBytes32.wrap(raw);
        Block block = mock(Block.class);
        when(block.getHashLow()).thenReturn(hash);
        if (payloadChunks > 0) {
            byte[] remark = new byte[32];
            System.arraycopy(io.xdag.xrc.XrcConstants.REMARK_MAGIC, 0, remark, 0, 4);
            remark[4] = io.xdag.xrc.XrcConstants.VERSION;
            remark[5] = io.xdag.xrc.XrcOp.CALL.getCode();
            remark[6] = (byte) ((payloadChunks >>> 8) & 0xff);
            remark[7] = (byte) (payloadChunks & 0xff);
            BlockInfo info = new BlockInfo();
            info.setRemark(remark);
            when(block.getInfo()).thenReturn(info);
        }
        blocks.put(hash, block);
        gasLimits.put(hash, gasLimit);

        byte[] address = new byte[20];
        address[19] = (byte) (sender + 1);
        return new OrphanBlockStoreImpl.OrphanMeta()
                .setHashlow(hash)
                .setNonce(index + 1L)
                .setTx(true)
                .setTime(System.currentTimeMillis() + index)
                .setFee(fee)
                .setAddress(address);
    }

    private OrphanBlockStoreImpl.OrphanMeta orphanMeta(int index, long gasLimit, long fee) {
        return orphanMeta(index, gasLimit, fee, index, 0);
    }

    private OrphanBlockStoreImpl.OrphanMeta orphan(int index, long gasLimit, long fee) {
        OrphanBlockStoreImpl.OrphanMeta meta = orphanMeta(index, gasLimit, fee);
        store.addOrphanToMemory(meta, new byte[] {(byte) index});
        return meta;
    }

    @Test
    public void packingStopsAtTheBlockGasLimit() {
        // Three 20M-gas transactions cannot fit into a 30M-gas block: only one is packed.
        orphan(0, 20_000_000L, 3_000_000_000L);
        orphan(1, 20_000_000L, 2_000_000_000L);
        orphan(2, 20_000_000L, 1_000_000_000L);

        List<OrphanBlockStoreImpl.OrphanMeta> packed = store.selectBlocks(16, Long.MAX_VALUE, true);
        assertEquals(1, packed.size());
        assertTrue(engine.gasLimitOf(blocks.get(packed.get(0).getHashlow()))
                <= XrcConstants.BLOCK_GAS_LIMIT);
    }

    @Test
    public void aSmallerTransactionFillsTheRemainingGas() {
        orphan(0, 20_000_000L, 3_000_000_000L);
        orphan(1, 20_000_000L, 2_000_000_000L);
        orphan(2, 10_000_000L, 1_000_000_000L);

        List<OrphanBlockStoreImpl.OrphanMeta> packed = store.selectBlocks(16, Long.MAX_VALUE, true);
        assertEquals(2, packed.size());
        long gas = 0;
        for (OrphanBlockStoreImpl.OrphanMeta meta : packed) {
            gas += engine.gasLimitOf(blocks.get(meta.getHashlow()));
        }
        assertEquals(XrcConstants.BLOCK_GAS_LIMIT, gas);
    }


    @Test
    public void mainRefPackingStopsAtTheBlockGasLimit() {
        OrphanBlockStoreImpl.OrphanMeta first = orphanMeta(0, 20_000_000L, 3_000_000_000L);
        OrphanBlockStoreImpl.OrphanMeta second = orphanMeta(1, 20_000_000L, 2_000_000_000L);
        store.getMainRef().add(first);
        store.getMainRef().add(second);

        List<OrphanBlockStoreImpl.OrphanMeta> packed = store.selectBlocks(16, Long.MAX_VALUE, true);
        assertEquals(1, packed.size());
        assertEquals(first, packed.get(0));
        assertTrue("a transaction that does not fit stays queued",
                store.getMainRef().contains(second));
    }

    @Test
    public void packingStopsAtThePerAddressPayloadLimit() {
        OrphanBlockStoreImpl.OrphanMeta first = orphanMeta(0, 1_000_000L, 3, 2, 64);
        OrphanBlockStoreImpl.OrphanMeta second = orphanMeta(1, 1_000_000L, 2, 2, 64);
        OrphanBlockStoreImpl.OrphanMeta third = orphanMeta(2, 1_000_000L, 1, 2, 64);
        store.getMainRef().add(first);
        store.getMainRef().add(second);
        store.getMainRef().add(third);

        List<OrphanBlockStoreImpl.OrphanMeta> packed = store.selectBlocks(16, Long.MAX_VALUE, true);
        assertEquals(2, packed.size());
        assertTrue(store.getMainRef().contains(third));
    }

    @Test
    public void packingStopsAtTheBlockPayloadLimit() {
        for (int i = 0; i < 5; i++) {
            store.getMainRef().add(orphanMeta(i, 1_000_000L, 10 - i, i, 64));
        }

        List<OrphanBlockStoreImpl.OrphanMeta> packed = store.selectBlocks(16, Long.MAX_VALUE, true);
        assertEquals(4, packed.size());
        assertFalse("the transaction over the block payload budget stays queued",
                packed.contains(store.getMainRef().peekLast()));
    }

    @Test
    public void nonXrcOrphansAreNotChargedGas() {
        when(engine.isXrcTransaction(any())).thenReturn(false);
        orphan(0, 20_000_000L, 3_000_000_000L);
        orphan(1, 20_000_000L, 2_000_000_000L);

        List<OrphanBlockStoreImpl.OrphanMeta> packed = store.selectBlocks(16, Long.MAX_VALUE, true);
        assertEquals(2, packed.size());
    }
}
