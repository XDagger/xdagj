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

import io.xdag.db.rocksdb.InMemoryKVSource;
import io.xdag.evm.chainspec.ConstantinopleSpec;
import io.xdag.utils.BytesUtils;
import org.apache.tuweni.bytes.Bytes;
import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class XrcGasMarketTest {

    @Test
    public void testBaseFeeStaysAtTarget() {
        assertEquals(200L, XrcGasMarket.nextBaseFee(200L, XrcConstants.BLOCK_GAS_TARGET));
    }

    @Test
    public void testBaseFeeRisesOnFullBlock() {
        assertEquals(225L, XrcGasMarket.nextBaseFee(200L, XrcConstants.BLOCK_GAS_LIMIT));
    }

    @Test
    public void testBaseFeeFallsOnEmptyBlock() {
        assertEquals(175L, XrcGasMarket.nextBaseFee(200L, 0L));
    }

    @Test
    public void testBaseFeeFloorPreventsZeroFeeRegime() {
        assertEquals(XrcConstants.MIN_BASE_FEE, XrcGasMarket.nextBaseFee(XrcConstants.MIN_BASE_FEE, 0L));
        assertEquals(XrcConstants.MIN_BASE_FEE, XrcGasMarket.nextBaseFee(XrcConstants.MIN_BASE_FEE + 1, 0L));
        assertTrue(XrcConstants.MIN_BASE_FEE > 0);
    }

    @Test
    public void testBaseFeeIsBounded() {
        assertEquals(XrcConstants.MAX_BASE_FEE,
                XrcGasMarket.nextBaseFee(XrcConstants.MAX_BASE_FEE, XrcConstants.BLOCK_GAS_LIMIT));
        assertEquals(XrcConstants.MIN_BASE_FEE, XrcGasMarket.nextBaseFee(0L, 0L));
        assertEquals(XrcConstants.MIN_BASE_FEE, XrcGasMarket.nextBaseFee(1L, 0L));
    }

    @Test
    public void sequentialBlocksReopenCleanly() {
        XrcContractStore store = new XrcContractStore(new InMemoryKVSource());
        XrcGasMarket market = new XrcGasMarket(store, 0);
        market.initialize();

        market.beginBlock(1);
        market.commitBlock(new XrcBlockContext(1, XrcConstants.INITIAL_BASE_FEE,
                XrcConstants.BLOCK_GAS_LIMIT, Bytes.wrap(new byte[20])));

        XrcGasMarket reopened = new XrcGasMarket(store, 0);
        reopened.initialize();
        assertEquals(1L, reopened.lastBlockHeight());
        reopened.beginBlock(2);
    }

    @Test
    public void emptyBlockIsRecoveredAfterCrashBeforeCommit() {
        XrcContractStore store = new XrcContractStore(new InMemoryKVSource());
        XrcGasMarket market = new XrcGasMarket(store, 0);
        market.initialize();

        // A main block without contract transactions starts and applies, then the process dies
        // before finishBlock. beginBlock must have recorded the in-progress height.
        market.beginBlock(1);

        XrcGasMarket reopened = new XrcGasMarket(store, 0);
        assertEquals("the interrupted empty block must be finalized, not left as a gap", 1L,
                reopened.initialize());
        assertEquals(1L, reopened.lastBlockHeight());
        assertTrue(reopened.hasGasUsed(1));
        assertEquals(0L, reopened.gasUsedAt(1));
        assertEquals(XrcGasMarket.nextBaseFee(XrcConstants.INITIAL_BASE_FEE, 0L),
                reopened.currentBaseFee());
        reopened.beginBlock(2);
    }

    @Test
    public void heightGapIsRejectedInsteadOfInventingEmptyBlocks() {
        XrcContractStore store = new XrcContractStore(new InMemoryKVSource());
        XrcGasMarket market = new XrcGasMarket(store, 0);
        market.initialize();

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> market.beginBlock(3));
        assertTrue(error.getMessage().contains("gap"));
        assertEquals(0L, market.lastBlockHeight());
    }

    @Test
    public void inconsistentHeightMarkerIsRejectedAtStartup() {
        XrcContractStore store = new XrcContractStore(new InMemoryKVSource());
        XrcGasMarket market = new XrcGasMarket(store, 0);
        market.initialize();
        store.putMeta("lastBlockHeight".getBytes(StandardCharsets.UTF_8),
                BytesUtils.longToBytes(5, false));

        XrcGasMarket reopened = new XrcGasMarket(store, 0);
        IllegalStateException error = assertThrows(IllegalStateException.class, reopened::initialize);
        assertTrue(error.getMessage().contains("missing base-fee record"));
    }

    @Test
    public void testPayloadBlocksAddIntrinsicGas() {
        XrcEnvelope envelope = XrcEnvelope.create(XrcOp.CALL, 1, 1, 100_000, 200L, 0,
                Bytes.wrap(new byte[20]), Bytes.wrap(new byte[20]), Bytes.EMPTY);
        long baseCost = new ConstantinopleSpec().getTransactionCost(
                new XrcTransaction(envelope, 200L, 0));
        long headerCost = new XrcGasSpec().getTransactionCost(
                new XrcTransaction(envelope, 200L, 0)) - baseCost;
        long chainedCost = new XrcGasSpec().getTransactionCost(
                new XrcTransaction(envelope, 200L, 3));
        assertEquals(baseCost + headerCost
                        + 3L * XrcConstants.CHUNK_BYTES * XrcConstants.PAYLOAD_GAS_PER_BYTE,
                chainedCost);
    }

    @Test
    public void testBlockGasContextEnforcesAggregateLimit() {
        XrcBlockContext context = new XrcBlockContext(1, 200L, XrcConstants.BLOCK_GAS_LIMIT,
                Bytes.wrap(new byte[20]));
        assertTrue(context.canFit(10_000_000L));
        context.addGasUsed(25_000_000L);
        assertFalse(context.canFit(10_000_000L));
        assertTrue(context.canFit(5_000_000L));
        assertEquals(5_000_000L, context.remainingGas());
        try {
            context.addGasUsed(6_000_000L);
            throw new AssertionError("the block gas budget must not be exceeded");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("exceeded"));
        }
    }

    @Test
    public void testPruneBeforeKeepsReorgWindow() {
        XrcContractStore store = new XrcContractStore(new InMemoryKVSource());
        XrcGasMarket market = new XrcGasMarket(store, 0);
        market.initialize();
        for (long height = 1; height <= 10; height++) {
            market.beginBlock(height);
            market.commitBlock(new XrcBlockContext(height, market.baseFeeAt(height),
                    XrcConstants.BLOCK_GAS_LIMIT, Bytes.wrap(new byte[20])));
        }
        // A record older than the retention window is removed, a recent one is kept.
        long oldHeight = 1;
        long recentHeight = 10;
        market.pruneBefore(oldHeight + XrcConstants.GAS_RECORD_RETENTION_BLOCKS + 5);
        assertEquals(0L, market.gasUsedAt(oldHeight));
        assertTrue(market.hasGasUsed(recentHeight));

        // Pruning right at the boundary must keep every record inside the reorg window.
        XrcGasMarket second = new XrcGasMarket(store, 0);
        second.initialize();
        second.pruneBefore(second.lastBlockHeight() + 1);
        assertTrue(second.hasGasUsed(second.lastBlockHeight()));
        assertEquals(market.baseFeeAt(recentHeight), second.baseFeeAt(recentHeight));
    }
}
