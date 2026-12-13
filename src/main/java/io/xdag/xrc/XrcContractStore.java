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

import io.xdag.db.rocksdb.KVSource;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.tuweni.bytes.Bytes;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Raw key/value access to the contract state database.
 *
 * <p>All contract state lives in a dedicated RocksDB database ({@code DatabaseName.CONTRACT}).
 * Keys are prefixed with one of the {@link XrcConstants#STATE_ACCOUNT} .. {@code STATE_META}
 * tags, which also makes prefix scans (for example deleting all storage of a self-destructed
 * contract) cheap.</p>
 */
public class XrcContractStore {

    public static final byte[] META_STATE_DIGEST = "stateDigest".getBytes(StandardCharsets.UTF_8);
    public static final byte[] META_LAST_HEIGHT = "lastHeight".getBytes(StandardCharsets.UTF_8);
    public static final byte[] META_LAST_JOURNAL = "lastJournal".getBytes(StandardCharsets.UTF_8);
    public static final byte[] META_REVERTED_TX = "revertedTx".getBytes(StandardCharsets.UTF_8);
    /** Written when contract state can no longer be trusted; a restart must be refused. */
    public static final byte[] META_STATE_CORRUPTED = "stateCorrupted".getBytes(StandardCharsets.UTF_8);
    /** Native units held as refundable storage deposits. */
    public static final byte[] META_STORAGE_DEPOSIT_POOL =
            "storageDepositPool".getBytes(StandardCharsets.UTF_8);
    /** Native units destroyed by contract gas fees (base fee burn). */
    public static final byte[] META_BURNED_SUPPLY =
            "burnedSupply".getBytes(StandardCharsets.UTF_8);

    private final KVSource<byte[], byte[]> db;

    public XrcContractStore(KVSource<byte[], byte[]> db) {
        this.db = db;
    }

    public void init() {
        db.init();
    }

    public void close() {
        db.close();
    }

    public void reset() {
        db.reset();
    }

    public KVSource<byte[], byte[]> getDb() {
        return db;
    }

    // ------------------------------------------------------------------
    // raw access
    // ------------------------------------------------------------------

    public byte[] get(byte[] key) {
        return db.get(key);
    }

    public void put(byte[] key, byte[] value) {
        db.put(key, value);
    }

    public void delete(byte[] key) {
        db.delete(key);
    }

    public void writeBatch(java.util.Map<byte[], byte[]> puts, java.util.Collection<byte[]> deletes) {
        db.writeBatch(puts, deletes);
    }

    /**
     * Returns all (key, value) pairs whose key starts with the given prefix.
     */
    public List<Pair<byte[], byte[]>> prefix(byte[] prefix) {
        List<Pair<byte[], byte[]>> result = new ArrayList<>(db.prefixKeyAndValueLookup(prefix));
        return result;
    }

    // ------------------------------------------------------------------
    // keys and records
    // ------------------------------------------------------------------

    public static byte[] accountKey(Bytes address20) {
        return Bytes.concatenate(Bytes.of(XrcConstants.STATE_ACCOUNT), address20).toArray();
    }

    public static byte[] storagePrefix(Bytes address20) {
        return Bytes.concatenate(Bytes.of(XrcConstants.STATE_STORAGE), address20).toArray();
    }

    public static byte[] storageKey(Bytes address20, Bytes key32) {
        return Bytes.concatenate(Bytes.of(XrcConstants.STATE_STORAGE), address20, key32).toArray();
    }

    public static byte[] payloadRefKey(Bytes head32) {
        return Bytes.concatenate(Bytes.of(XrcConstants.STATE_PAYLOAD_REF), head32).toArray();
    }

    public static byte[] payloadRefPrefix() {
        return new byte[] {XrcConstants.STATE_PAYLOAD_REF};
    }

    public static byte[] receiptKey(Bytes txHash32) {
        return Bytes.concatenate(Bytes.of(XrcConstants.STATE_RECEIPT), txHash32).toArray();
    }

    public static byte[] journalKey(Bytes txHash32) {
        return Bytes.concatenate(Bytes.of(XrcConstants.STATE_JOURNAL), txHash32).toArray();
    }

    public static byte[] journalIndexKey(long height, Bytes txHash32) {
        return Bytes.concatenate(Bytes.of(XrcConstants.STATE_JOURNAL_INDEX),
                Bytes.wrap(longToBytes(height)), txHash32).toArray();
    }

    public static byte[] journalHeightPrefix(long height) {
        return Bytes.concatenate(Bytes.of(XrcConstants.STATE_JOURNAL_INDEX),
                Bytes.wrap(longToBytes(height))).toArray();
    }

    public static byte[] receiptIndexKey(long height, Bytes txHash32) {
        return Bytes.concatenate(Bytes.of(XrcConstants.STATE_RECEIPT_INDEX),
                Bytes.wrap(longToBytes(height)), txHash32).toArray();
    }

    public static byte[] receiptHeightPrefix(long height) {
        return Bytes.concatenate(Bytes.of(XrcConstants.STATE_RECEIPT_INDEX),
                Bytes.wrap(longToBytes(height))).toArray();
    }

    private static byte[] longToBytes(long value) {
        byte[] out = new byte[8];
        for (int i = 7; i >= 0; i--) {
            out[i] = (byte) value;
            value >>>= 8;
        }
        return out;
    }

    /** Prefix of all metadata keys whose name starts with {@code prefix}. */
    public static byte[] metaPrefix(String prefix) {
        return Bytes.concatenate(Bytes.of(XrcConstants.STATE_META),
                Bytes.wrap(prefix.getBytes(StandardCharsets.UTF_8))).toArray();
    }

    public static byte[] metaKey(byte[] name) {
        return Bytes.concatenate(Bytes.of(XrcConstants.STATE_META), Bytes.wrap(name)).toArray();
    }

    public XrcAccount getAccount(Bytes address20) {
        return XrcAccount.deserialize(get(accountKey(address20)));
    }

    public void putAccount(Bytes address20, XrcAccount account) {
        put(accountKey(address20), account.serialize());
    }

    public byte[] getMeta(byte[] name) {
        return get(metaKey(name));
    }

    public void putMeta(byte[] name, byte[] value) {
        put(metaKey(name), value);
    }
}
