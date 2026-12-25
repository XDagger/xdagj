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
package io.xdag.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import io.xdag.Network;
import org.junit.Test;

public class ConsensusParamsTest {

    /** Frozen checksum of the published consensus-params manifest. */
    private static final String MANIFEST_SHA256 =
            "dbe2744f0ba215656de863a0d2b3d20b8d3f711fdfe6544e5afc55adacd51fc1";

    @Test
    public void manifestChecksumIsFrozen() {
        assertEquals(MANIFEST_SHA256, ConsensusParams.checksum());
    }

    @Test
    public void manifestContainsTheFrozenValues() {
        String manifest = ConsensusParams.manifest();
        assertTrue(manifest.contains("evm.version=byzantium+constantinople"));
        assertTrue(manifest.contains("chainId.mainnet=22596"));
        assertTrue(manifest.contains("block.gasLimit=30000000"));
        assertTrue(manifest.contains("block.gasTarget=15000000"));
        assertTrue(manifest.contains("tx.maxGasLimit=10000000"));
        assertTrue(manifest.contains("payload.maxChunks=64"));
        assertTrue(manifest.contains("payload.maxEnvelopeBytes=26624"));
        assertTrue(manifest.contains("payload.maxChunksPerBlock=256"));
        assertTrue(manifest.contains("payload.maxChunksPerAddress=128"));
        assertTrue(manifest.contains("baseFee.initial=200"));
        assertTrue(manifest.contains("fee.burnBaseFee=true"));
        assertTrue(manifest.contains("storage.depositPerByte=100000"));
    }

    @Test
    public void acceptsAValidMainnetConfiguration() {
        ConsensusParams.validateXrc(Network.MAINNET, true, 1_000_000L,
                ConsensusParams.MAINNET_CHAIN_ID, ConsensusParams.MAX_TX_GAS_LIMIT,
                ConsensusParams.MAX_PAYLOAD_CHUNKS);
    }

    @Test
    public void rejectsActivationHeightContradictingEnabledFlag() {
        expectFailure(() -> ConsensusParams.validateXrc(Network.MAINNET, false, 1L,
                ConsensusParams.MAINNET_CHAIN_ID, ConsensusParams.MAX_TX_GAS_LIMIT,
                ConsensusParams.MAX_PAYLOAD_CHUNKS));
        expectFailure(() -> ConsensusParams.validateXrc(Network.MAINNET, true, -1L,
                ConsensusParams.MAINNET_CHAIN_ID, ConsensusParams.MAX_TX_GAS_LIMIT,
                ConsensusParams.MAX_PAYLOAD_CHUNKS));
        expectFailure(() -> ConsensusParams.validateXrc(Network.MAINNET, true, -2L,
                ConsensusParams.MAINNET_CHAIN_ID, ConsensusParams.MAX_TX_GAS_LIMIT,
                ConsensusParams.MAX_PAYLOAD_CHUNKS));
    }

    @Test
    public void rejectsAChainIdThatDoesNotMatchTheNetwork() {
        expectFailure(() -> ConsensusParams.validateXrc(Network.MAINNET, true, 1L,
                ConsensusParams.TESTNET_CHAIN_ID, ConsensusParams.MAX_TX_GAS_LIMIT,
                ConsensusParams.MAX_PAYLOAD_CHUNKS));
        expectFailure(() -> ConsensusParams.validateXrc(Network.TESTNET, true, 1L,
                12345, ConsensusParams.MAX_TX_GAS_LIMIT, ConsensusParams.MAX_PAYLOAD_CHUNKS));
    }

    @Test
    public void rejectsOverridingFrozenLimitsOnPublicNetworks() {
        expectFailure(() -> ConsensusParams.validateXrc(Network.MAINNET, true, 1L,
                ConsensusParams.MAINNET_CHAIN_ID, ConsensusParams.MAX_TX_GAS_LIMIT - 1,
                ConsensusParams.MAX_PAYLOAD_CHUNKS));
        expectFailure(() -> ConsensusParams.validateXrc(Network.MAINNET, true, 1L,
                ConsensusParams.MAINNET_CHAIN_ID, ConsensusParams.MAX_TX_GAS_LIMIT,
                ConsensusParams.MAX_PAYLOAD_CHUNKS - 1));
        expectFailure(() -> ConsensusParams.validateXrc(Network.MAINNET, true, 1L,
                ConsensusParams.MAINNET_CHAIN_ID, ConsensusParams.MAX_TX_GAS_LIMIT,
                ConsensusParams.MAX_PAYLOAD_CHUNKS + 1));
    }

    @Test
    public void devnetMayUseItsOwnChainIdAndLowerLimits() {
        ConsensusParams.validateXrc(Network.DEVNET, true, 0L, 4242,
                ConsensusParams.MAX_TX_GAS_LIMIT, ConsensusParams.MAX_PAYLOAD_CHUNKS);
        ConsensusParams.validateXrc(Network.DEVNET, true, 0L,
                ConsensusParams.DEVNET_CHAIN_ID, 1_000_000L, 8);
    }

    private static void expectFailure(Runnable runnable) {
        try {
            runnable.run();
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }
}
