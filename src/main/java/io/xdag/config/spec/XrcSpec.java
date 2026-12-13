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

package io.xdag.config.spec;

/**
 * Configuration of the XRC smart contract layer.
 *
 * <p>Activation is height based: a node executes contract transactions only for main blocks whose
 * height is greater than or equal to {@link #getXrcActivationHeight()}. A negative activation
 * height disables the layer entirely (the node then behaves exactly like a pre-XRC node).</p>
 */
public interface XrcSpec {

    /**
     * Whether the XRC execution engine is enabled at all.
     */
    boolean isXrcEnabled();

    /**
     * Main chain height at which XRC activates. {@code -1} means "never".
     */
    long getXrcActivationHeight();

    /**
     * Replay-protection chain id embedded in every envelope.
     */
    int getXrcChainId();

    /**
     * Upper bound of the gas a single contract transaction may request.
     */
    long getXrcMaxGasLimit();

    /**
     * Maximum number of payload chunks accepted for a single transaction.
     */
    int getXrcMaxPayloadChunks();

    /**
     * Optional abort height. When positive, contract execution stops after this height and the
     * node logs a fatal configuration warning. This is an emergency brake for testnet/devnet
     * only; it must not be used after a mainnet activation without a network wide decision.
     */
    long getXrcAbortHeight();

    /**
     * When enabled, historical contract receipts, journals, gas-market records and state digests
     * are kept forever (archive node). Archive mode is a local storage policy; it does not change
     * consensus.
     */
    boolean isXrcArchiveMode();
}
