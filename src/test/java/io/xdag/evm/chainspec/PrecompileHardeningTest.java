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
package io.xdag.evm.chainspec;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.xdag.evm.DataWord;
import io.xdag.evm.client.Repository;
import io.xdag.evm.program.InternalTransaction;
import io.xdag.evm.program.ProgramResult;
import org.apache.tuweni.bytes.Bytes;
import org.junit.Test;

/**
 * Edge cases for the stateful precompiles: ECRecover input validation and ModExp declared-length
 * handling.
 */
public class PrecompileHardeningTest {

    private final BasePrecompiledContracts contracts = new BasePrecompiledContracts();

    private PrecompiledContract contract(int address) {
        return contracts.getContractForAddress(DataWord.of(address));
    }

    private static PrecompiledContractContext context(Bytes data) {
        return new PrecompiledContractContext() {
            private final Repository repository = mock(Repository.class);
            private final ProgramResult result = mock(ProgramResult.class);
            private final InternalTransaction tx = mock(InternalTransaction.class);

            {
                when(tx.getData()).thenReturn(data);
            }

            @Override
            public Repository getTrack() {
                return repository;
            }

            @Override
            public ProgramResult getResult() {
                return result;
            }

            @Override
            public InternalTransaction getInternalTransaction() {
                return tx;
            }
        };
    }

    private static String word(long value) {
        return String.format("%064x", value);
    }

    private static Bytes ecRecoverInput(long v, boolean dirtyV) {
        String vWord = dirtyV
                ? "01" + "00000000000000000000000000000000000000000000000000000000000000"
                : "00000000000000000000000000000000000000000000000000000000000000" + String.format("%02x", v);
        return Bytes.fromHexString("14431339128bd25f2c7f93baa611e367"
                + "472048757f4ad67f6d71a5ca0da550f5"
                + vWord
                + "51e4dbbbcebade695a3f0fdf10beb8b5"
                + "f83fda161e1a3105a14c41168bf3dce0"
                + "46eabf35680328e26ef4579caf8aeb2c"
                + "f9ece05dbf67a4f3d1f28c7b1d0e3546");
    }

    @Test
    public void ecRecoverAcceptsV27() {
        Bytes result = contract(1).execute(context(ecRecoverInput(27, false))).getRight();
        assertEquals("000000000000000000000000cc9a4f6461ee2c7794bffa47b0a24b47eb012194",
                result.toUnprefixedHexString());
    }

    @Test
    public void ecRecoverRejectsLegacyV0AndV1() {
        assertEquals(Bytes.EMPTY, contract(1).execute(context(ecRecoverInput(0, false))).getRight());
        assertEquals(Bytes.EMPTY, contract(1).execute(context(ecRecoverInput(1, false))).getRight());
    }

    @Test
    public void ecRecoverRejectsDirtyVWord() {
        assertEquals(Bytes.EMPTY, contract(1).execute(context(ecRecoverInput(27, true))).getRight());
    }

    @Test
    public void ecRecoverRejectsOutOfRangeV() {
        assertEquals(Bytes.EMPTY, contract(1).execute(context(ecRecoverInput(29, false))).getRight());
        assertEquals(Bytes.EMPTY, contract(1).execute(context(ecRecoverInput(255, false))).getRight());
    }

    @Test
    public void ecRecoverAcceptsShortInputAsZeroPadded() {
        // Only the hash is supplied; v, r and s are zero-extended, so recovery must fail cleanly.
        Bytes data = Bytes.fromHexString(
                "14431339128bd25f2c7f93baa611e367472048757f4ad67f6d71a5ca0da550f5");
        assertEquals(Bytes.EMPTY, contract(1).execute(context(data)).getRight());
    }

    @Test
    public void modExpZeroBaseAndZeroModulusShortCircuits() {
        for (String expLen : new String[] {word(0), word(0x7fffffffL), word(0xffffffffL)}) {
            Bytes data = Bytes.fromHexString(word(0) + expLen + word(0));
            assertEquals(0L, contract(5).getGasForData(data));
            assertEquals(Bytes.EMPTY, contract(5).execute(context(data)).getRight());
        }
    }

    @Test
    public void modExpOversizedDeclaredLengthIsUnaffordableAndAllocatesNothing() {
        Bytes data = Bytes.fromHexString(word(65537) + word(1) + word(1) + "03" + "ffff");
        assertEquals(Long.MAX_VALUE, contract(5).getGasForData(data));
        assertEquals(Bytes.EMPTY, contract(5).execute(context(data)).getRight());
    }

    @Test
    public void modExpHugeExponentLengthDoesNotOverflowGas() {
        Bytes data = Bytes.fromHexString(word(1) + word(0x7fffffffL) + word(1) + "03");
        assertEquals(Long.MAX_VALUE, contract(5).getGasForData(data));
        assertEquals(Bytes.EMPTY, contract(5).execute(context(data)).getRight());
    }

    @Test
    public void modExpZeroModulusKeepsResultLength() {
        Bytes data = Bytes.fromHexString(
                word(1) + word(1) + word(32) + "03" + "02" + "00".repeat(32));
        Bytes result = contract(5).execute(context(data)).getRight();
        assertEquals(32, result.size());
        assertEquals(Bytes.wrap(new byte[32]), result);
    }
}
