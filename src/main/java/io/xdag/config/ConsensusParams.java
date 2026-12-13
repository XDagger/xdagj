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

import io.xdag.Network;
import io.xdag.crypto.hash.HashUtils;
import io.xdag.xrc.XrcConstants;
import org.apache.tuweni.bytes.Bytes;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Frozen consensus parameters of the XRC layer (C0.2).
 *
 * <p>The manifest below is the canonical textual form of every value that affects block
 * validity. Mainnet and testnet nodes refuse to start when an operator overrides a value with
 * anything other than the frozen value, so these parameters are constants for consensus
 * purposes even though they still appear in the configuration file for visibility. Devnet stays
 * flexible (chain id, lower local limits) because it is not a public network.</p>
 */
public final class ConsensusParams {

    /** Replay-protection chain id of the public networks. */
    public static final int MAINNET_CHAIN_ID = 22596;
    public static final int TESTNET_CHAIN_ID = 22597;
    public static final int DEVNET_CHAIN_ID = 22598;

    /** EVM fork implemented by the node: Byzantium plus the Constantinople extensions. */
    public static final String EVM_VERSION = "byzantium+constantinople";

    /** Frozen per-transaction gas cap. */
    public static final long MAX_TX_GAS_LIMIT = XrcConstants.DEFAULT_MAX_GAS_LIMIT;

    /** Frozen payload cap. */
    public static final int MAX_PAYLOAD_CHUNKS = XrcConstants.MAX_PAYLOAD_CHUNKS;

    private ConsensusParams() {
    }

    /**
     * Canonical manifest lines. The order, separators and formatting are part of the checksum and
     * must not be changed without a protocol upgrade.
     */
    public static List<String> manifestLines() {
        return List.of(
                "evm.version=" + EVM_VERSION,
                "chainId.mainnet=" + MAINNET_CHAIN_ID,
                "chainId.testnet=" + TESTNET_CHAIN_ID,
                "chainId.devnet=" + DEVNET_CHAIN_ID,
                "block.gasLimit=" + XrcConstants.BLOCK_GAS_LIMIT,
                "block.gasTarget=" + XrcConstants.BLOCK_GAS_TARGET,
                "tx.maxGasLimit=" + MAX_TX_GAS_LIMIT,
                "payload.maxChunks=" + MAX_PAYLOAD_CHUNKS,
                "payload.chunkBytes=" + XrcConstants.CHUNK_BYTES,
                "payload.maxEnvelopeBytes=" + XrcConstants.MAX_ENVELOPE_BYTES,
                "payload.maxChunksPerBlock=" + XrcConstants.MAX_PAYLOAD_CHUNKS_PER_BLOCK,
                "payload.maxChunksPerAddress=" + XrcConstants.MAX_PAYLOAD_CHUNKS_PER_ADDRESS,
                "baseFee.initial=" + XrcConstants.INITIAL_BASE_FEE,
                "baseFee.min=" + XrcConstants.MIN_BASE_FEE,
                "baseFee.max=" + XrcConstants.MAX_BASE_FEE,
                "baseFee.changeDenominator=" + XrcConstants.BASE_FEE_CHANGE_DENOMINATOR,
                "fee.burnBaseFee=" + XrcConstants.BURN_BASE_FEE,
                "gasPrice.max=" + XrcConstants.MAX_GAS_PRICE,
                "fee.payloadGasPerByte=" + XrcConstants.PAYLOAD_GAS_PER_BYTE,
                "fee.payloadBlockGas=" + XrcConstants.PAYLOAD_BLOCK_GAS,
                "storage.depositPerByte=" + XrcConstants.STORAGE_DEPOSIT_PER_BYTE);
    }

    /** Canonical manifest text (one {@code key=value} line per parameter, newline terminated). */
    public static String manifest() {
        return String.join("\n", manifestLines()) + "\n";
    }

    /** SHA-256 of {@link #manifest()}, hex encoded. */
    public static String checksum() {
        return HashUtils.sha256(Bytes.wrap(manifest().getBytes(StandardCharsets.UTF_8)))
                .toUnprefixedHexString();
    }

    /** Expected frozen chain id for a public network, or {@code null} for devnet. */
    public static Integer frozenChainId(Network network) {
        if (network == Network.MAINNET) {
            return MAINNET_CHAIN_ID;
        }
        if (network == Network.TESTNET) {
            return TESTNET_CHAIN_ID;
        }
        return null;
    }

    /**
     * Validates the XRC configuration against the frozen values (C0.2 and C5.4).
     *
     * @throws IllegalArgumentException when the configuration is inconsistent or overrides a
     *                                  frozen value on a public network
     */
    public static void validateXrc(Network network, boolean enabled, long activationHeight,
                                   int chainId, long maxGasLimit, int maxPayloadChunks) {
        if (activationHeight < -1) {
            throw new IllegalArgumentException(
                    "xrc.activationHeight must be -1 (disabled) or a non-negative height");
        }
        if (enabled && activationHeight < 0) {
            throw new IllegalArgumentException(
                    "xrc.enabled=true requires xrc.activationHeight >= 0");
        }
        if (!enabled && activationHeight >= 0) {
            throw new IllegalArgumentException(
                    "xrc.enabled=false requires xrc.activationHeight = -1");
        }
        if (chainId <= 0) {
            throw new IllegalArgumentException("xrc.chainId must be positive");
        }
        if (maxGasLimit <= 0) {
            throw new IllegalArgumentException("xrc.maxGasLimit must be positive");
        }
        if (maxPayloadChunks <= 0 || maxPayloadChunks > MAX_PAYLOAD_CHUNKS) {
            throw new IllegalArgumentException(
                    "xrc.maxPayloadChunks must be between 1 and " + MAX_PAYLOAD_CHUNKS);
        }

        Integer expected = frozenChainId(network);
        if (expected == null) {
            return;
        }
        if (chainId != expected) {
            throw new IllegalArgumentException(String.format(
                    "xrc.chainId %d does not match the frozen %s chain id %d",
                    chainId, network, expected));
        }
        if (maxGasLimit != MAX_TX_GAS_LIMIT) {
            throw new IllegalArgumentException(String.format(
                    "xrc.maxGasLimit %d does not match the frozen value %d on %s",
                    maxGasLimit, MAX_TX_GAS_LIMIT, network));
        }
        if (maxPayloadChunks != MAX_PAYLOAD_CHUNKS) {
            throw new IllegalArgumentException(String.format(
                    "xrc.maxPayloadChunks %d does not match the frozen value %d on %s",
                    maxPayloadChunks, MAX_PAYLOAD_CHUNKS, network));
        }
    }
}
