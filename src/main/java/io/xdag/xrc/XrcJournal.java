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

import io.xdag.utils.SimpleDecoder;
import io.xdag.utils.SimpleEncoder;

import java.util.ArrayList;
import java.util.List;

/**
 * The undo journal of one applied contract transaction.
 *
 * <p>XDAG has a DAG/PoW main chain that can be re-organized. Contract state must therefore be
 * reversible. For every applied contract transaction the engine writes the <em>pre-image</em> of
 * every mutated key (contract account, storage slot or ledger balance) into the journal before
 * applying the changes. Unwinding a main block replays the journal in reverse and restores the
 * previous state digest.</p>
 */
public final class XrcJournal {

    public static final byte VERSION = 1;
    public static final byte ENTRY_STATE = 0;
    public static final byte ENTRY_BALANCE = 1;
    /** The ADDRESS.AMOUNT_SUM aggregate, journaled separately from per-address balances. */
    public static final byte ENTRY_AMOUNT_SUM = 2;

    private final byte[] txHash;
    private final byte[] blockHash;
    private final long mainHeight;
    private final byte[] oldDigest;
    private final byte[] newDigest;
    private final List<Entry> entries;

    public XrcJournal(byte[] txHash, byte[] blockHash, long mainHeight, byte[] oldDigest, byte[] newDigest,
                      List<Entry> entries) {
        this.txHash = txHash;
        this.blockHash = blockHash;
        this.mainHeight = mainHeight;
        this.oldDigest = oldDigest;
        this.newDigest = newDigest;
        this.entries = entries == null ? new ArrayList<>() : entries;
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

    public byte[] getOldDigest() {
        return oldDigest;
    }

    public byte[] getNewDigest() {
        return newDigest;
    }

    public List<Entry> getEntries() {
        return entries;
    }

    public byte[] serialize() {
        SimpleEncoder encoder = new SimpleEncoder();
        encoder.writeByte(VERSION);
        encoder.writeBytes(txHash);
        encoder.writeBytes(blockHash);
        encoder.writeLong(mainHeight);
        encoder.writeBytes(oldDigest);
        encoder.writeBytes(newDigest);
        encoder.writeInt(entries.size());
        for (Entry entry : entries) {
            encoder.writeByte(entry.type);
            encoder.writeBytes(entry.key);
            encoder.writeBoolean(entry.hadOldValue);
            encoder.writeBytes(entry.oldValue == null ? new byte[0] : entry.oldValue);
        }
        return encoder.toBytes();
    }

    public static XrcJournal deserialize(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        SimpleDecoder decoder = new SimpleDecoder(data);
        byte version = decoder.readByte();
        if (version != VERSION) {
            throw new IllegalArgumentException("unsupported journal version: " + version);
        }
        byte[] txHash = decoder.readBytes();
        byte[] blockHash = decoder.readBytes();
        long mainHeight = decoder.readLong();
        byte[] oldDigest = decoder.readBytes();
        byte[] newDigest = decoder.readBytes();
        int count = decoder.readInt();
        List<Entry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            byte type = decoder.readByte();
            byte[] key = decoder.readBytes();
            boolean hadOldValue = decoder.readBoolean();
            byte[] oldValue = decoder.readBytes();
            entries.add(new Entry(type, key, hadOldValue, hadOldValue ? oldValue : null));
        }
        return new XrcJournal(txHash, blockHash, mainHeight, oldDigest, newDigest, entries);
    }

    /** One mutated key with its previous value. */
    public static final class Entry {
        public final byte type;
        public final byte[] key;
        public final boolean hadOldValue;
        public final byte[] oldValue;

        public Entry(byte type, byte[] key, boolean hadOldValue, byte[] oldValue) {
            this.type = type;
            this.key = key;
            this.hadOldValue = hadOldValue;
            this.oldValue = oldValue;
        }

        public static Entry state(byte[] key, byte[] oldValue) {
            return new Entry(ENTRY_STATE, key, oldValue != null, oldValue);
        }

        public static Entry balance(byte[] address20, byte[] oldValue) {
            return new Entry(ENTRY_BALANCE, address20, oldValue != null, oldValue);
        }

        public static Entry amountSum(byte[] oldValue) {
            return new Entry(ENTRY_AMOUNT_SUM, new byte[0], oldValue != null, oldValue);
        }
    }
}
