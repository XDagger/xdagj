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

import io.xdag.Kernel;
import io.xdag.config.Config;
import io.xdag.core.Address;
import io.xdag.core.Block;
import io.xdag.core.BlockWrapper;
import io.xdag.core.ImportResult;
import io.xdag.core.XdagField;
import io.xdag.crypto.keys.AddressUtils;
import io.xdag.crypto.keys.ECKeyPair;
import io.xdag.utils.HashUtils;
import io.xdag.utils.XdagTime;
import lombok.Getter;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.MutableBytes32;
import org.apache.tuweni.units.bigints.UInt64;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * Wallet side helper that builds, signs and submits XRC contract transactions.
 *
 * <p>A deployment or call turns into one transaction block plus N payload blocks. The payload
 * blocks are submitted first (the transaction block references them, so they must exist), then
 * the transaction block itself is connected and broadcast.</p>
 *
 * <p>The transaction block carries no ledger fee: gas is charged inside the contract execution as
 * {@code gasUsed * gasPrice}, paid from the sender balance to the main block coinbase. The wallet
 * therefore only has to provide a gas limit and a gas price bid.</p>
 */
public class XrcService {

    private final Kernel kernel;
    private final Config config;
    private final XrcEngine engine;

    public XrcService(Kernel kernel) {
        this.kernel = kernel;
        this.config = kernel.getConfig();
        this.engine = kernel.getXrcEngine();
    }

    public boolean isAvailable() {
        return engine != null;
    }

    public XrcEngine getEngine() {
        return engine;
    }

    /**
     * Builds a contract deployment transaction (payload blocks + signed transaction block).
     */
    public Submission deploy(ECKeyPair key, UInt64 nonce, long gasLimit, long gasPrice, long value,
                             byte[] initCode) throws XrcValidationException {
        return build(XrcOp.CREATE, key, nonce, gasLimit, gasPrice, value,
                Bytes.wrap(initCode), Bytes.EMPTY);
    }

    public Submission deploy(ECKeyPair key, UInt64 nonce, long gasLimit, long value, byte[] initCode)
            throws XrcValidationException {
        return deploy(key, nonce, gasLimit, engine.getSuggestedGasPrice(), value, initCode);
    }

    /**
     * Builds a contract call transaction.
     */
    public Submission call(ECKeyPair key, UInt64 nonce, Bytes contract20, byte[] callData, long gasLimit,
                           long gasPrice, long value) throws XrcValidationException {
        if (contract20 == null || contract20.size() != 20) {
            throw new XrcValidationException("contract address must be 20 bytes");
        }
        return build(XrcOp.CALL, key, nonce, gasLimit, gasPrice, value,
                callData == null ? Bytes.EMPTY : Bytes.wrap(callData), contract20);
    }

    public Submission call(ECKeyPair key, UInt64 nonce, Bytes contract20, byte[] callData, long gasLimit,
                           long value) throws XrcValidationException {
        return call(key, nonce, contract20, callData, gasLimit, engine.getSuggestedGasPrice(), value);
    }

    /**
     * Compatibility overload for callers that still pass a legacy ledger fee. The ledger fee is
     * ignored; the current suggested gas price is used instead.
     */
    public Submission deploy(ECKeyPair key, UInt64 nonce, long gasLimit, long value, byte[] initCode,
                             io.xdag.core.XAmount ignoredFee) throws XrcValidationException {
        return deploy(key, nonce, gasLimit, engine.getSuggestedGasPrice(), value, initCode);
    }

    /**
     * Compatibility overload for callers that still pass a legacy ledger fee.
     */
    public Submission call(ECKeyPair key, UInt64 nonce, Bytes contract20, byte[] callData, long gasLimit,
                           long value, io.xdag.core.XAmount ignoredFee) throws XrcValidationException {
        return call(key, nonce, contract20, callData, gasLimit, engine.getSuggestedGasPrice(), value);
    }

    private Submission build(XrcOp op, ECKeyPair key, UInt64 nonce, long gasLimit, long gasPrice, long value,
                             Bytes data, Bytes to20) throws XrcValidationException {
        requireAvailable();
        long nextHeight = kernel.getBlockchain() == null
                ? 0
                : kernel.getBlockchain().getLatestMainBlockNumber() + 1;
        if (!engine.isActivated(nextHeight)) {
            throw new XrcValidationException("XRC is not active yet (activation height "
                    + engine.getActivationHeight() + ", next main height " + nextHeight + ")");
        }
        if (nonce == null) {
            throw new XrcValidationException("transaction nonce is required");
        }
        if (gasPrice <= 0 || gasPrice > XrcConstants.MAX_GAS_PRICE) {
            throw new XrcValidationException("gas price out of range: " + gasPrice);
        }
        if (gasLimit > engine.getMaxGasLimit()) {
            throw new XrcValidationException("gas limit above the local maximum: " + engine.getMaxGasLimit());
        }
        if (value < 0) {
            throw new XrcValidationException("value must be non negative");
        }
        Bytes sender20 = AddressUtils.toBytesAddress(key.getPublicKey());

        XrcEnvelope envelope = XrcEnvelope.create(op, engine.getChainId(), nonce.toLong(), gasLimit, gasPrice,
                value, sender20, to20, data);
        envelope.validate(engine.getChainId(), engine.getMaxGasLimit());

        List<byte[]> chunkBytes = XrcPayload.split(envelope.getEncoded());
        int chunkCount = chunkBytes.size();
        if (chunkCount > engine.getMaxPayloadChunks()) {
            throw new XrcValidationException("payload needs " + chunkCount + " blocks, the limit is "
                    + engine.getMaxPayloadChunks() + " (max " + (chunkCount * XrcConstants.CHUNK_BYTES) + " bytes)");
        }
        XrcRemark remark = XrcRemark.fromEnvelope(envelope, chunkCount);

        long intrinsic = intrinsicGas(envelope, chunkCount);
        if (gasLimit < intrinsic) {
            throw new XrcValidationException("gas limit " + gasLimit + " is below the intrinsic cost " + intrinsic);
        }
        if (engine.getBaseFee() > gasPrice) {
            throw new XrcValidationException("gas price " + gasPrice + " is below the current base fee "
                    + engine.getBaseFee() + "; use at least " + engine.getSuggestedGasPrice());
        }

        long timestamp = XdagTime.getCurrentTimestamp();
        List<Block> payloadBlocks = XrcPayload.buildChain(XrcPayload.of(config), envelope, chunkBytes, timestamp);

        MutableBytes32 senderHash = MutableBytes32.create();
        senderHash.set(8, sender20);
        List<Address> links = new ArrayList<>();
        // The ledger fee is zero: gas is settled by the contract engine. The input and the change
        // output only keep the regular account transaction shape.
        links.add(new Address(senderHash.mutableCopy(), XdagField.FieldType.XDAG_FIELD_INPUT,
                io.xdag.core.XAmount.ZERO, true));
        links.add(new Address(senderHash.mutableCopy(), XdagField.FieldType.XDAG_FIELD_OUTPUT,
                io.xdag.core.XAmount.ZERO, true));
        links.add(new Address(payloadBlocks.get(0).getHashLow(), XdagField.FieldType.XDAG_FIELD_OUT,
                io.xdag.core.XAmount.ZERO, false));

        Block txBlock = Block.withRawRemark(config, timestamp, links, null, false, List.of(key),
                remarkBytes(remark), 0, io.xdag.core.XAmount.ZERO, nonce);
        txBlock.signOut(key);

        Bytes contractAddress = op == XrcOp.CREATE
                ? Bytes.wrap(HashUtils.calcNewAddress(sender20.toArray(), nonce.toLong()))
                : to20;
        return new Submission(op, txBlock, payloadBlocks, envelope, contractAddress,
                envelope.getMaxGasCost(), gasPrice);
    }

    private static byte[] remarkBytes(XrcRemark remark) {
        byte[] bytes = new byte[32];
        System.arraycopy(XrcConstants.REMARK_MAGIC, 0, bytes, 0, 4);
        bytes[4] = remark.getVersion();
        bytes[5] = remark.getOp().getCode();
        bytes[6] = (byte) ((remark.getChunkCount() >>> 8) & 0xff);
        bytes[7] = (byte) (remark.getChunkCount() & 0xff);
        System.arraycopy(remark.getHash(), 0, bytes, 8, remark.getHash().length);
        return bytes;
    }

    /**
     * Converts a 20-byte address to the internal 32-byte XDAG address layout.
     */
    public static byte[] toXdagAddress(Bytes address20) {
        MutableBytes32 address = MutableBytes32.create();
        address.set(8, address20);
        return address.toArray();
    }

    /**
     * Registers payload blocks and the transaction block with the local chain and broadcasts them.
     *
     * @return true when the transaction block was accepted locally (not necessarily mined yet)
     */
    public boolean submit(Submission submission) {
        requireAvailable();
        // payload blocks are a chain: connect the tail first so that every block finds its
        // successor when it is validated
        List<Block> payloads = new ArrayList<>(submission.getPayloadBlocks());
        for (int i = payloads.size() - 1; i >= 0; i--) {
            Block payload = payloads.get(i);
            ImportResult result = kernel.getSyncMgr().validateAndAddNewBlock(
                    new BlockWrapper(payload, config.getNodeSpec().getTTL()));
            kernel.getChannelMgr().sendNewBlock(new BlockWrapper(payload, config.getNodeSpec().getTTL()));
            if (result != ImportResult.IMPORTED_BEST && result != ImportResult.IMPORTED_NOT_BEST
                    && result != ImportResult.EXIST && result != ImportResult.IN_MEM) {
                return false;
            }
        }
        Block txBlock = submission.getTransactionBlock();
        ImportResult result = kernel.getSyncMgr().validateAndAddNewBlock(
                new BlockWrapper(txBlock, config.getNodeSpec().getTTL()));
        if (result == ImportResult.IMPORTED_BEST || result == ImportResult.IMPORTED_NOT_BEST) {
            kernel.getChannelMgr().sendNewBlock(new BlockWrapper(txBlock, config.getNodeSpec().getTTL()));
            // Track the pending nonce of the sender exactly like the plain transfer path does.
            for (Address input : txBlock.getInputs()) {
                if (input.getType() == XdagField.FieldType.XDAG_FIELD_INPUT) {
                    kernel.getAddressStore().updateTxQuantity(
                            io.xdag.utils.BytesUtils.byte32ToArray(input.getAddress()).toArray(),
                            txBlock.getTxNonceField().getTransactionNonce());
                }
            }
            return true;
        }
        return result == ImportResult.EXIST;
    }

    /**
     * Exact intrinsic gas cost of an XRC transaction (EVM transaction cost plus the payload
     * surcharge). The executor enforces this value at execution time.
     */
    public static long intrinsicGas(XrcEnvelope envelope, int chunkCount) {
        long cost = new XrcGasSpec().getTransactionCost(
                new XrcTransaction(envelope, envelope.getGasPrice(), chunkCount));
        return Math.addExact(cost, XrcGasSpec.memoryExpansionGas(envelope.getData().size()));
    }

    private void requireAvailable() {
        if (!isAvailable()) {
            throw new IllegalStateException("XRC smart contracts are disabled on this node");
        }
    }

    /**
     * The result of building an XRC transaction.
     */
    @Getter
    public static class Submission {
        private final XrcOp op;
        private final Block transactionBlock;
        private final List<Block> payloadBlocks;
        private final XrcEnvelope envelope;
        private final Bytes contractAddress;
        private final BigInteger maxGasCost;
        private final long gasPrice;

        public Submission(XrcOp op, Block transactionBlock, List<Block> payloadBlocks, XrcEnvelope envelope,
                          Bytes contractAddress, BigInteger maxGasCost, long gasPrice) {
            this.op = op;
            this.transactionBlock = transactionBlock;
            this.payloadBlocks = payloadBlocks;
            this.envelope = envelope;
            this.contractAddress = contractAddress;
            this.maxGasCost = maxGasCost;
            this.gasPrice = gasPrice;
        }
    }
}
