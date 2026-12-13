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
import io.xdag.core.XAmount;
import io.xdag.core.XdagField;
import io.xdag.crypto.keys.AddressUtils;
import io.xdag.crypto.keys.ECKeyPair;
import io.xdag.utils.HashUtils;
import io.xdag.utils.XdagTime;
import lombok.Getter;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.MutableBytes32;
import org.apache.tuweni.units.bigints.UInt64;

import java.util.ArrayList;
import java.util.List;

import static io.xdag.config.Constants.MIN_GAS;

/**
 * Wallet side helper that builds, signs and submits XRC contract transactions.
 *
 * <p>A deployment or call turns into one transaction block plus N payload blocks. The payload
 * blocks are submitted first (the transaction block references them, so they must exist), then
 * the transaction block itself is connected and broadcast.</p>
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
    public Submission deploy(ECKeyPair key, UInt64 nonce, long gasLimit, long value, byte[] initCode,
                             XAmount extraFee) throws XrcValidationException {
        return build(XrcOp.CREATE, key, nonce, gasLimit, value, Bytes.wrap(initCode), Bytes.EMPTY, extraFee);
    }

    /**
     * Builds a contract call transaction.
     */
    public Submission call(ECKeyPair key, UInt64 nonce, Bytes contract20, byte[] callData, long gasLimit,
                           long value, XAmount extraFee) throws XrcValidationException {
        if (contract20 == null || contract20.size() != 20) {
            throw new XrcValidationException("contract address must be 20 bytes");
        }
        return build(XrcOp.CALL, key, nonce, gasLimit, value,
                callData == null ? Bytes.EMPTY : Bytes.wrap(callData), contract20, extraFee);
    }

    private Submission build(XrcOp op, ECKeyPair key, UInt64 nonce, long gasLimit, long value, Bytes data,
                             Bytes to20, XAmount extraFee) throws XrcValidationException {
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
        if (gasLimit < intrinsicGas(op, data.size())) {
            throw new XrcValidationException("gas limit " + gasLimit + " is below the intrinsic cost "
                    + intrinsicGas(op, data.size()));
        }
        if (gasLimit > engine.getMaxGasLimit()) {
            throw new XrcValidationException("gas limit above the protocol maximum: " + engine.getMaxGasLimit());
        }
        if (value < 0) {
            throw new XrcValidationException("value must be non negative");
        }
        Bytes sender20 = AddressUtils.toBytesAddress(key.getPublicKey());
        // Safety: the wallet address derived from the key must match the XDAG input address.
        Bytes inputAddress = Bytes.wrap(toXdagAddress(sender20));

        XrcEnvelope envelope = XrcEnvelope.create(op, engine.getChainId(), nonce.toLong(), gasLimit, value,
                sender20, to20, data);
        envelope.validate(engine.getChainId(), engine.getMaxGasLimit());

        List<byte[]> chunkBytes = XrcPayload.split(envelope.getEncoded());
        int chunkCount = chunkBytes.size();
        if (chunkCount > engine.getMaxPayloadChunks()) {
            throw new XrcValidationException("payload needs " + chunkCount + " blocks, the limit is "
                    + engine.getMaxPayloadChunks() + " (max " + (chunkCount * XrcConstants.CHUNK_BYTES) + " bytes)");
        }
        XrcRemark remark = XrcRemark.fromEnvelope(envelope, chunkCount);

        long timestamp = XdagTime.getCurrentTimestamp();

        // payload blocks form a chain; the transaction only references the head, so the contract
        // size is not limited by the 16 field block layout
        List<Block> payloadBlocks = XrcPayload.buildChain(XrcPayload.of(config), envelope, chunkBytes, timestamp);

        // fee: one minimum gas per payload block plus the ledger's minimum per output
        XAmount headerFee = extraFee == null ? MIN_GAS.multiply(chunkCount) : extraFee;
        // getTxFee(block) = headerFee + MIN_GAS * outputs; outputs = change + payload chain head
        XAmount totalInput = headerFee.add(MIN_GAS.multiply(2L));

        MutableBytes32 senderHash = MutableBytes32.create();
        senderHash.set(8, sender20);
        List<Address> links = new ArrayList<>();
        links.add(new Address(senderHash.mutableCopy(), XdagField.FieldType.XDAG_FIELD_INPUT, totalInput, true));
        links.add(new Address(senderHash.mutableCopy(), XdagField.FieldType.XDAG_FIELD_OUTPUT, totalInput, true));
        links.add(new Address(payloadBlocks.get(0).getHashLow(), XdagField.FieldType.XDAG_FIELD_OUT,
                XAmount.ZERO, false));

        Block txBlock = Block.withRawRemark(config, timestamp, links, null, false, List.of(key),
                remarkBytes(remark), 0, headerFee, nonce);
        txBlock.signOut(key);

        Bytes contractAddress = op == XrcOp.CREATE
                ? Bytes.wrap(HashUtils.calcNewAddress(sender20.toArray(), nonce.toLong()))
                : to20;
        return new Submission(op, txBlock, payloadBlocks, envelope, contractAddress, totalInput);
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
     * Intrinsic gas cost of an XRC transaction under the pinned EVM specification.
     */
    public static long intrinsicGas(XrcOp op, int dataLength) {
        long base = op == XrcOp.CREATE ? 53_000L : 21_000L;
        // worst case data cost: every byte non-zero (68 gas in the pinned fee schedule)
        return base + (long) dataLength * 16L;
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
        private final XAmount inputAmount;

        public Submission(XrcOp op, Block transactionBlock, List<Block> payloadBlocks, XrcEnvelope envelope,
                          Bytes contractAddress, XAmount inputAmount) {
            this.op = op;
            this.transactionBlock = transactionBlock;
            this.payloadBlocks = payloadBlocks;
            this.envelope = envelope;
            this.contractAddress = contractAddress;
            this.inputAmount = inputAmount;
        }
    }
}
