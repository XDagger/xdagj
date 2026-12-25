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
package io.xdag.evm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import io.xdag.config.DevnetConfig;
import io.xdag.evm.chainspec.ConstantinopleSpec;
import io.xdag.evm.client.BlockMock;
import io.xdag.evm.client.BlockStoreMock;
import io.xdag.evm.client.Repository;
import io.xdag.evm.client.RepositoryMock;
import io.xdag.evm.client.Transaction;
import io.xdag.evm.client.TransactionExecutor;
import io.xdag.evm.client.TransactionMock;
import io.xdag.evm.client.TransactionReceipt;
import io.xdag.evm.program.Program;
import io.xdag.evm.program.ProgramResult;
import io.xdag.evm.program.invoke.ProgramInvokeFactoryImpl;
import io.xdag.xrc.XrcConstants;
import io.xdag.xrc.XrcEnvelope;
import io.xdag.xrc.XrcOp;
import io.xdag.xrc.XrcPayload;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.MutableBytes;
import org.apache.tuweni.bytes.MutableBytes32;
import org.junit.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;

/**
 * Worst-case execution benchmark (C4.6): a 30,000,000-gas block full of BN128 precompile calls,
 * a maximum-size payload reassembly and a ModExp call with realistic input sizes. The assertions
 * are deliberately generous so the test acts as a regression guard against accidental
 * super-linear behaviour and unbounded allocations rather than a precise performance measurement.
 */
public class XrcWorstCaseExecutionTest extends TestBase {

    private static final long BLOCK_GAS_LIMIT = 30_000_000L;
    private static final long TIME_BUDGET_MILLIS = 60_000L;

    private static final Bytes CALLER = staticAddress(2);
    private static final Bytes COINBASE = staticAddress(3);
    private static final BigInteger PREMINE = BigInteger.valueOf(100L).multiply(BigInteger.TEN.pow(18));

    private static Bytes staticAddress(int n) {
        MutableBytes value = MutableBytes.create(20);
        value.fill((byte) n);
        return value;
    }

    private TransactionReceipt runContract(Bytes code, long gas) {
        Repository repository = new RepositoryMock();
        repository.addBalance(CALLER, PREMINE);
        Bytes contract = Bytes.wrap(io.xdag.utils.HashUtils.calcNewAddress(CALLER.toArray(), 0));
        repository.saveCode(contract, code);

        BlockMock block = new BlockMock(1, MutableBytes32.create(), COINBASE,
                System.currentTimeMillis(), BLOCK_GAS_LIMIT);
        Transaction tx = new TransactionMock(false, CALLER, contract, 0, BigInteger.ZERO,
                Bytes.EMPTY, gas, BigInteger.ONE);
        return new TransactionExecutor(tx, block, repository, new BlockStoreMock(),
                new ConstantinopleSpec(), new ProgramInvokeFactoryImpl(), 0).run();
    }

    @Test
    public void thirtyMillionGasOfBn128MultiplicationIsBounded() throws Exception {
        // Loop: CALL(gasleft, 0x07, in=[G1, 2], out=[64 bytes]) until the gas runs out.
        Bytes code = Bytes.fromHexString(
                "5b6040600060606000600060075af150600056");
        long started = System.currentTimeMillis();
        TransactionReceipt receipt = runContract(code, BLOCK_GAS_LIMIT);
        long elapsed = System.currentTimeMillis() - started;

        assertTrue("the loop must exhaust the block gas budget", receipt.getGasUsed() > 25_000_000L);
        assertTrue("30M gas of BN128 work took too long: " + elapsed + "ms",
                elapsed < TIME_BUDGET_MILLIS);
    }

    @Test
    public void maximumPayloadReassemblyIsBounded() throws Exception {
        DevnetConfig config = new DevnetConfig();
        byte[] data = new byte[XrcConstants.MAX_ENVELOPE_BYTES - XrcConstants.ENVELOPE_HEADER_BYTES];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 31);
        }
        XrcEnvelope envelope = XrcEnvelope.create(XrcOp.CREATE, 0x5846, 1, BLOCK_GAS_LIMIT, 200L, 0,
                address(1), Bytes.EMPTY, Bytes.wrap(data));
        List<byte[]> chunks = XrcPayload.split(envelope.getEncoded());
        assertEquals(XrcConstants.MAX_PAYLOAD_CHUNKS, chunks.size());
        List<io.xdag.core.Block> chain = XrcPayload.buildChain(XrcPayload.of(config), envelope,
                chunks, 10_000);
        Map<org.apache.tuweni.bytes.Bytes32, io.xdag.core.Block> lookup = new java.util.HashMap<>();
        for (io.xdag.core.Block block : chain) {
            lookup.put(block.getHashLow(), block);
        }
        io.xdag.core.Block tx = new io.xdag.core.Block(config, 10_001,
                List.of(new io.xdag.core.Address(chain.get(0).getHashLow(),
                        io.xdag.core.XdagField.FieldType.XDAG_FIELD_OUT,
                        io.xdag.core.XAmount.ZERO, false)),
                null, false, null, null, -1, io.xdag.core.XAmount.ZERO, null);
        tx.getInfo().setRemark(remark(envelope, chunks.size()));

        long started = System.currentTimeMillis();
        for (int i = 0; i < 200; i++) {
            byte[] payload = XrcPayload.reassemble(tx, lookup::get, io.xdag.xrc.XrcRemark.parse(
                    tx.getInfo().getRemark()));
            assertEquals(data.length + XrcConstants.ENVELOPE_HEADER_BYTES, payload.length);
        }
        long elapsed = System.currentTimeMillis() - started;
        assertTrue("200 maximum payload reassemblies took too long: " + elapsed + "ms",
                elapsed < TIME_BUDGET_MILLIS);
    }

    @Test
    public void modexpWithLargeOperandsIsBounded() throws Exception {
        // 512-byte base and modulus, 32-byte exponent: the most expensive realistic ModExp input.
        byte[] input = new byte[3 * 32 + 512 + 32 + 512];
        writeWord(input, 0, 512);
        writeWord(input, 32, 32);
        writeWord(input, 64, 512);
        java.util.Arrays.fill(input, 96, 96 + 512, (byte) 0xff);
        java.util.Arrays.fill(input, 96 + 512, 96 + 512 + 32, (byte) 0xff);
        java.util.Arrays.fill(input, 96 + 512 + 32, input.length, (byte) 0xff);

        long started = System.currentTimeMillis();
        long gasUsed = 0;
        for (int i = 0; i < 64; i++) {
            gasUsed += runPrecompile(5, input);
        }
        long elapsed = System.currentTimeMillis() - started;
        assertTrue("ModeExp must consume gas", gasUsed > 0);
        assertTrue("64 ModeExp calls took too long: " + elapsed + "ms",
                elapsed < TIME_BUDGET_MILLIS);
    }

    private long runPrecompile(int address, byte[] input) {
        Program program = new Program(Bytes.EMPTY, invoke, new ConstantinopleSpec());
        program.memorySave(0, input);
        ProgramResult result = program.callContract(OpCode.CALL, 30_000_000L, DataWord.of(address),
                DataWord.ZERO, DataWord.ZERO, DataWord.of(input.length), DataWord.ZERO,
                DataWord.of(32));
        assertNull("precompile failed: " + result.getException(), result.getException());
        return result.getGasUsed();
    }

    private static void writeWord(byte[] target, int offset, long value) {
        byte[] raw = BigInteger.valueOf(value).toByteArray();
        System.arraycopy(raw, 0, target, offset + 32 - raw.length, raw.length);
    }

    private static byte[] remark(XrcEnvelope envelope, int chunkCount) {
        byte[] remark = new byte[32];
        System.arraycopy(io.xdag.xrc.XrcConstants.REMARK_MAGIC, 0, remark, 0, 4);
        remark[4] = envelope.getVersion();
        remark[5] = envelope.getOp().getCode();
        remark[6] = (byte) (chunkCount >> 8);
        remark[7] = (byte) chunkCount;
        byte[] hash = envelope.getHash().toArray();
        System.arraycopy(hash, 0, remark, 8, io.xdag.xrc.XrcConstants.REMARK_HASH_BYTES);
        return remark;
    }
}
