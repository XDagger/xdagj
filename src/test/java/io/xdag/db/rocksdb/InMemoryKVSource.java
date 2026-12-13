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

import org.apache.commons.lang3.tuple.Pair;
import org.apache.tuweni.bytes.Bytes;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Deterministic in-memory {@link KVSource} for unit tests that only need key/value and prefix
 * semantics.
 */
public class InMemoryKVSource implements KVSource<byte[], byte[]> {

    private final Map<Bytes, byte[]> data = new HashMap<>();
    private String name = "memory";
    private boolean alive = true;

    @Override
    public String getName() {
        return name;
    }

    @Override
    public void setName(String name) {
        this.name = name;
    }

    @Override
    public boolean isAlive() {
        return alive;
    }

    @Override
    public void init() {
        alive = true;
    }

    @Override
    public void close() {
        alive = false;
    }

    @Override
    public void reset() {
        data.clear();
    }

    @Override
    public void put(byte[] key, byte[] val) {
        data.put(Bytes.wrap(key.clone()), val == null ? null : val.clone());
    }

    @Override
    public byte[] get(byte[] key) {
        byte[] value = data.get(Bytes.wrap(key));
        return value == null ? null : value.clone();
    }

    @Override
    public void delete(byte[] key) {
        data.remove(Bytes.wrap(key));
    }

    @Override
    public Set<byte[]> keys() {
        Set<byte[]> keys = new HashSet<>();
        for (Bytes key : data.keySet()) {
            keys.add(key.toArray());
        }
        return keys;
    }

    @Override
    public List<byte[]> prefixKeyLookup(byte[] prefix) {
        List<byte[]> keys = new ArrayList<>();
        for (Pair<byte[], byte[]> row : prefixKeyAndValueLookup(prefix)) {
            keys.add(row.getKey());
        }
        return keys;
    }

    @Override
    public void fetchPrefix(byte[] prefix, Function<Pair<byte[], byte[]>, Boolean> func) {
        for (Pair<byte[], byte[]> row : prefixKeyAndValueLookup(prefix)) {
            if (!func.apply(row)) {
                return;
            }
        }
    }

    @Override
    public List<byte[]> prefixValueLookup(byte[] prefix) {
        List<byte[]> values = new ArrayList<>();
        for (Pair<byte[], byte[]> row : prefixKeyAndValueLookup(prefix)) {
            values.add(row.getValue());
        }
        return values;
    }

    @Override
    public List<Pair<byte[], byte[]>> prefixKeyAndValueLookup(byte[] prefix) {
        List<Pair<byte[], byte[]>> rows = new ArrayList<>();
        for (Map.Entry<Bytes, byte[]> entry : data.entrySet()) {
            byte[] key = entry.getKey().toArray();
            if (startsWith(key, prefix)) {
                byte[] value = entry.getValue();
                rows.add(Pair.of(key, value == null ? null : value.clone()));
            }
        }
        return rows;
    }

    private static boolean startsWith(byte[] key, byte[] prefix) {
        if (key.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (key[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
