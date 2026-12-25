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

import io.xdag.utils.BytesUtils;
import io.xdag.utils.SimpleDecoder;
import io.xdag.utils.SimpleEncoder;
import org.apache.tuweni.bytes.Bytes;

import java.util.ArrayList;
import java.util.List;

/**
 * The result of executing one XRC transaction, persisted under {@code STATE_RECEIPT}.
 */
public final class XrcReceipt {

    public static final byte VERSION = 3;

    private final byte[] txHash;
    private final byte[] blockHash;
    private final long mainHeight;
    private final byte[] sender;
    private final byte[] contract;
    private final XrcOp op;
    private final boolean success;
    private final long gasUsed;
    private final long gasPrice;
    private final long feePaid;
    private final long feeBurned;
    private final long minerFee;
    private final long value;
    private final Bytes returnData;
    private final List<XrcLog> logs;
    private final String error;

    public XrcReceipt(byte[] txHash, byte[] blockHash, long mainHeight, byte[] sender, byte[] contract,
                      XrcOp op, boolean success, long gasUsed, long gasPrice, long feePaid, long feeBurned,
                      long minerFee, long value, Bytes returnData, List<XrcLog> logs, String error) {
        this.txHash = txHash;
        this.blockHash = blockHash;
        this.mainHeight = mainHeight;
        this.sender = sender;
        this.contract = contract;
        this.op = op;
        this.success = success;
        this.gasUsed = gasUsed;
        this.gasPrice = gasPrice;
        this.feePaid = feePaid;
        this.feeBurned = feeBurned;
        this.minerFee = minerFee;
        this.value = value;
        this.returnData = returnData == null ? Bytes.EMPTY : returnData;
        this.logs = logs == null ? new ArrayList<>() : logs;
        this.error = error == null ? "" : error;
    }

    public byte[] getTxHash() {
        return txHash;
    }

    public byte[] getBlockHash() {
        return blockHash;
    }

    public long getMainHeight() {
        return mainHeight;
    }

    public byte[] getSender() {
        return sender;
    }

    public byte[] getContract() {
        return contract;
    }

    public XrcOp getOp() {
        return op;
    }

    public boolean isSuccess() {
        return success;
    }

    public long getGasUsed() {
        return gasUsed;
    }

    public long getGasPrice() {
        return gasPrice;
    }

    public long getFeePaid() {
        return feePaid;
    }

    public long getFeeBurned() {
        return feeBurned;
    }

    public long getMinerFee() {
        return minerFee;
    }

    public long getValue() {
        return value;
    }

    public Bytes getReturnData() {
        return returnData;
    }

    public List<XrcLog> getLogs() {
        return logs;
    }

    public String getError() {
        return error;
    }

    public byte[] serialize() {
        SimpleEncoder encoder = new SimpleEncoder();
        encoder.writeByte(VERSION);
        encoder.writeBytes(txHash);
        encoder.writeBytes(blockHash);
        encoder.writeLong(mainHeight);
        encoder.writeBytes(sender);
        encoder.writeBytes(contract);
        encoder.writeByte(op == null ? 0 : op.getCode());
        encoder.writeBoolean(success);
        encoder.writeLong(gasUsed);
        encoder.writeLong(gasPrice);
        encoder.writeLong(feePaid);
        encoder.writeLong(feeBurned);
        encoder.writeLong(minerFee);
        encoder.writeLong(value);
        encoder.writeBytes(returnData.toArray());
        encoder.writeInt(logs.size());
        for (XrcLog log : logs) {
            encoder.writeBytes(log.getAddress().toArray());
            encoder.writeInt(log.getTopics().size());
            for (Bytes topic : log.getTopics()) {
                encoder.writeBytes(topic.toArray());
            }
            encoder.writeBytes(log.getData().toArray());
        }
        encoder.writeString(error);
        return encoder.toBytes();
    }

    public static XrcReceipt deserialize(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        SimpleDecoder decoder = new SimpleDecoder(data);
        byte version = decoder.readByte();
        if (version != VERSION) {
            throw new IllegalArgumentException("unsupported receipt version: " + version);
        }
        byte[] txHash = decoder.readBytes();
        byte[] blockHash = decoder.readBytes();
        long mainHeight = decoder.readLong();
        byte[] sender = decoder.readBytes();
        byte[] contract = decoder.readBytes();
        byte opCode = decoder.readByte();
        boolean success = decoder.readBoolean();
        long gasUsed = decoder.readLong();
        long gasPrice = decoder.readLong();
        long feePaid = decoder.readLong();
        long feeBurned = decoder.readLong();
        long minerFee = decoder.readLong();
        long value = decoder.readLong();
        Bytes returnData = Bytes.wrap(decoder.readBytes());
        int logCount = decoder.readInt();
        List<XrcLog> logs = new ArrayList<>(logCount);
        for (int i = 0; i < logCount; i++) {
            Bytes address = Bytes.wrap(decoder.readBytes());
            int topicCount = decoder.readInt();
            List<Bytes> topics = new ArrayList<>(topicCount);
            for (int j = 0; j < topicCount; j++) {
                topics.add(Bytes.wrap(decoder.readBytes()));
            }
            Bytes logData = Bytes.wrap(decoder.readBytes());
            logs.add(new XrcLog(address, topics, logData));
        }
        String error = decoder.readString();
        return new XrcReceipt(txHash, blockHash, mainHeight, sender, contract, XrcOp.of(opCode), success,
                gasUsed, gasPrice, feePaid, feeBurned, minerFee, value, returnData, logs, error);
    }

    @Override
    public String toString() {
        return "XrcReceipt{tx=" + BytesUtils.toHexString(txHash) +
                ", height=" + mainHeight +
                ", op=" + op +
                ", success=" + success +
                ", gasUsed=" + gasUsed +
                ", gasPrice=" + gasPrice +
                ", feePaid=" + feePaid +
                ", feeBurned=" + feeBurned +
                ", minerFee=" + minerFee +
                ", value=" + value +
                ", logs=" + logs.size() +
                (error.isEmpty() ? "" : ", error=" + error) +
                '}';
    }
}
