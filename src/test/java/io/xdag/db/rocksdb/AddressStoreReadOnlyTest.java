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

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.xdag.db.AddressStore;
import io.xdag.utils.BytesUtils;
import org.apache.tuweni.units.bigints.UInt64;
import org.junit.Test;

/**
 * RPC reads must not mutate the address database (C5.2).
 */
public class AddressStoreReadOnlyTest {

    private final KVSource<byte[], byte[]> source = mock(KVSource.class);
    private final AddressStoreImpl store = new AddressStoreImpl(source);
    private final byte[] address = filledAddress();

    private static byte[] filledAddress() {
        byte[] value = new byte[20];
        java.util.Arrays.fill(value, (byte) 0x11);
        return value;
    }

    @Test
    public void missingExecutedNonceIsReadWithoutInsert() {
        when(source.get(any())).thenReturn(null);

        assertEquals(UInt64.ZERO, store.getExecutedNonceNum(address));
        verify(source, never()).put(any(), any());
    }

    @Test
    public void existingExecutedNonceIsReadWithoutWrite() {
        byte[] key = BytesUtils.merge(AddressStore.EXECUTED_NONCE_NUM, address);
        when(source.get(key)).thenReturn(UInt64.valueOf(7).toBytes().toArray());

        assertEquals(UInt64.valueOf(7), store.getExecutedNonceNum(address));
        verify(source, never()).put(any(), any());
    }
}
