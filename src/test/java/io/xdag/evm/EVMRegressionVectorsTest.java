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

import static io.xdag.evm.BytecodeCompiler.compile;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import io.xdag.crypto.hash.HashUtils;
import io.xdag.evm.chainspec.ConstantinopleSpec;
import io.xdag.evm.chainspec.Spec;
import io.xdag.evm.client.Transaction;
import io.xdag.evm.client.TransactionExecutor;
import io.xdag.evm.client.TransactionMock;
import io.xdag.evm.client.TransactionReceipt;
import io.xdag.evm.program.Program;
import io.xdag.evm.program.ProgramResult;
import io.xdag.evm.program.invoke.ProgramInvokeFactoryImpl;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;

/**
 * Cross-checked vectors and boundary tests for the EVM features XRC relies on: the BN128
 * precompiles, EXTCODEHASH, CREATE2, STATICCALL, EIP-170, nested CREATE failure and SSTORE
 * refunds (C4.5). The expected values are the standard EIP-196 vectors and Ethereum constants.
 */
public class EVMRegressionVectorsTest extends TestTransactionBase {

    private static final Spec SPEC = new ConstantinopleSpec();
    private static final BigInteger G1_X = BigInteger.ONE;
    private static final BigInteger G1_Y = BigInteger.valueOf(2);
    /** 2 * G1 on alt_bn128 (EIP-196 / go-ethereum test vector). */
    private static final Bytes TWO_G1 = Bytes.fromHexString(
            "030644e72e131a029b85045b68181585d97816a916871ca8d3c208c16d87cfd3"
                    + "15ed738c0e0a7c92e7845f96b2ae9c0a68a6a449e3538fc7ff3ebf7a5a18a2c4");

    private final EVM evm = new EVM(SPEC);

    private static byte[] word(BigInteger value) {
        byte[] raw = value.toByteArray();
        byte[] out = new byte[32];
        int copy = Math.min(raw.length, 32);
        System.arraycopy(raw, raw.length - copy, out, 32 - copy, copy);
        return out;
    }

    private static byte[] word(long value) {
        return word(BigInteger.valueOf(value));
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    private ProgramResult callPrecompile(int address, byte[] input, long gas) {
        Program program = new Program(Bytes.EMPTY, invoke, SPEC);
        if (input.length > 0) {
            program.memorySave(0, input);
        }
        return program.callContract(OpCode.CALL, gas, DataWord.of(address), DataWord.ZERO,
                DataWord.ZERO, DataWord.of(input.length), DataWord.ZERO, DataWord.of(64));
    }

    private static byte[] deployer(byte[] runtime) {
        byte[] out;
        if (runtime.length < 0x100) {
            out = concat(new byte[] {0x60, (byte) runtime.length, 0x60, 0x0c, 0x60, 0x00, 0x39,
                    0x60, (byte) runtime.length, 0x60, 0x00, (byte) 0xf3}, runtime);
        } else {
            int len = runtime.length;
            out = concat(new byte[] {0x61, (byte) (len >> 8), (byte) len, 0x60, 0x0e, 0x60, 0x00,
                    0x39, 0x61, (byte) (len >> 8), (byte) len, 0x60, 0x00, (byte) 0xf3}, runtime);
        }
        return out;
    }

    private Bytes deployRuntime(byte[] runtime) {
        Bytes address = Bytes.wrap(io.xdag.utils.HashUtils.calcNewAddress(caller.toArray(), repository.getNonce(caller)));
        Transaction tx = new TransactionMock(true, caller, Bytes.EMPTY, repository.getNonce(caller),
                BigInteger.ZERO, Bytes.wrap(deployer(runtime)), 5_000_000L, gasPrice);
        TransactionReceipt receipt = new TransactionExecutor(tx, block, repository, blockStore, SPEC,
                new ProgramInvokeFactoryImpl(), 0).run();
        assertTrue(receipt.toString(), receipt.isSuccess());
        assertTrue(repository.getCode(address).size() > 0);
        return address;
    }

    private TransactionReceipt call(Bytes to, long gas) {
        Transaction tx = new TransactionMock(false, caller, to, repository.getNonce(caller),
                BigInteger.ZERO, Bytes.EMPTY, gas, gasPrice);
        return new TransactionExecutor(tx, block, repository, blockStore, SPEC,
                new ProgramInvokeFactoryImpl(), 0).run();
    }

    // ---------------------------------------------------------------- BN128

    @Test
    public void bn128AddOfTwoGeneratorsYieldsTwoG1() {
        byte[] input = concat(word(G1_X), word(G1_Y), word(G1_X), word(G1_Y));
        ProgramResult result = callPrecompile(6, input, 100_000);
        assertNull(String.valueOf(result.getException()), result.getException());
        assertEquals(TWO_G1, result.getReturnData());
    }

    @Test
    public void bn128AddOfInfinityIsInfinity() {
        ProgramResult result = callPrecompile(6, new byte[128], 100_000);
        assertNull(String.valueOf(result.getException()), result.getException());
        assertEquals(Bytes.wrap(new byte[64]), result.getReturnData());
    }

    @Test
    public void bn128MulOfGeneratorByTwoYieldsTwoG1() {
        byte[] input = concat(word(G1_X), word(G1_Y), word(2));
        ProgramResult result = callPrecompile(7, input, 100_000);
        assertNull(String.valueOf(result.getException()), result.getException());
        assertEquals(TWO_G1, result.getReturnData());
    }

    @Test
    public void bn128MulOfGeneratorByZeroIsInfinity() {
        byte[] input = concat(word(G1_X), word(G1_Y), word(0));
        ProgramResult result = callPrecompile(7, input, 100_000);
        assertNull(String.valueOf(result.getException()), result.getException());
        assertEquals(Bytes.wrap(new byte[64]), result.getReturnData());
    }

    @Test
    public void bn128InvalidPointFails() {
        byte[] input = concat(word(1), word(3), word(1), word(2));
        ProgramResult result = callPrecompile(6, input, 100_000);
        assertNotNull("a point outside the curve must fail", result.getException());
        assertTrue(result.getReturnData().isEmpty());
    }

    @Test
    public void bn128PairingOfEmptyInputIsOne() {
        ProgramResult result = callPrecompile(8, new byte[0], 200_000);
        assertNull(String.valueOf(result.getException()), result.getException());
        assertEquals(32, result.getReturnData().size());
        assertEquals(BigInteger.ONE, result.getReturnData().toUnsignedBigInteger());
    }

    @Test
    public void bn128PairingRejectsNonPairLength() {
        ProgramResult result = callPrecompile(8, new byte[1], 200_000);
        assertNotNull("pairing input must be a multiple of 192 bytes", result.getException());
    }

    @Test
    public void precompileOutOfGasFails() {
        byte[] input = concat(word(G1_X), word(G1_Y), word(G1_X), word(G1_Y));
        ProgramResult result = callPrecompile(6, input, 100);
        assertNotNull("500 gas are required for ecAdd", result.getException());
    }

    @Test
    public void ecrecoverShortInputReturnsEmpty() {
        ProgramResult result = callPrecompile(1, new byte[10], 10_000);
        assertTrue(result.getReturnData().isEmpty());
    }

    // ---------------------------------------------------------------- EXTCODEHASH

    @Test
    public void extCodeHashOfPrecompileAccountIsZero() {
        // EIP-1052 returns zero for accounts that are empty as defined by EIP-161. A precompile
        // address has no balance, nonce or code unless somebody funded it.
        String bytecode = "PUSH20 0x0000000000000000000000000000000000000006 EXTCODEHASH";
        Program program = new Program(compile(bytecode), invoke, SPEC);
        evm.step(program);
        evm.step(program);
        assertEquals(DataWord.ZERO, program.stackPop());
    }

    @Test
    public void extCodeHashOfEmptyAccountIsZero() {
        String bytecode = "PUSH20 0x00000000000000000000000000000000000000aa EXTCODEHASH";
        Program program = new Program(compile(bytecode), invoke, SPEC);
        evm.step(program);
        evm.step(program);
        assertEquals(DataWord.ZERO, program.stackPop());
    }

    // ---------------------------------------------------------------- CREATE2 / STATICCALL

    @Test
    public void create2DeploysChildAtDeterministicAddress() {
        // MSTORE(0, 0x60016000f3); CREATE2(value=0, offset=27, size=5, salt=0)
        byte[] factoryRuntime = Bytes.fromHexString("6460016000f360005260006005601b6000f500").toArray();
        Bytes factory = deployRuntime(factoryRuntime);

        TransactionReceipt receipt = call(factory, 1_000_000);
        assertTrue(receipt.toString(), receipt.isSuccess());
        Bytes child = Bytes.wrap(io.xdag.utils.HashUtils.calcSaltAddress(factory,
                Bytes.fromHexString("60016000f3"), Bytes32.ZERO));
        assertEquals("CREATE2 must deploy the one-byte runtime", 1, repository.getCode(child).size());
        assertEquals(Bytes.wrap(new byte[] {0x00}), repository.getCode(child));
    }

    @Test
    public void staticCallCannotWriteStorage() {
        Bytes writer = Bytes.wrap(io.xdag.utils.HashUtils.calcNewAddress(caller.toArray(), repository.getNonce(caller)));
        track.saveCode(writer, Bytes.fromHexString("6001600055"));
        // STATICCALL(gas=GAS, writer, 0, 0, 0, 0), then return the success flag.
        Bytes runtime = Bytes.fromHexString("6000600060006000" + "73"
                + writer.toUnprefixedHexString() + "5a" + "fa" + "600052" + "6020" + "6000" + "f3");
        Program program = new Program(runtime, invoke, SPEC);
        evm.play(program);

        ProgramResult result = program.getResult();
        assertNull(String.valueOf(result.getException()), result.getException());
        assertEquals("STATICCALL must report the failed SSTORE", 0,
                result.getReturnData().toUnsignedBigInteger().intValue());
        assertNull(track.getStorageRow(writer, DataWord.ZERO));
    }

    // ---------------------------------------------------------------- EIP-170 and nested CREATE

    @Test
    public void eip170AcceptsMaximumContractSize() {
        byte[] init = deployer(new byte[24576]);
        Transaction tx = new TransactionMock(true, caller, Bytes.EMPTY, repository.getNonce(caller),
                BigInteger.ZERO, Bytes.wrap(init), 10_000_000L, gasPrice);
        TransactionReceipt receipt = new TransactionExecutor(tx, block, repository, blockStore, SPEC,
                new ProgramInvokeFactoryImpl(), 0).run();
        assertTrue(receipt.toString(), receipt.isSuccess());
        Bytes address = Bytes.wrap(io.xdag.utils.HashUtils.calcNewAddress(caller.toArray(), 0));
        assertEquals(24576, repository.getCode(address).size());
    }

    @Test
    public void eip170RejectsOneByteOverMaximum() {
        byte[] init = deployer(new byte[24577]);
        Transaction tx = new TransactionMock(true, caller, Bytes.EMPTY, repository.getNonce(caller),
                BigInteger.ZERO, Bytes.wrap(init), 10_000_000L, gasPrice);
        TransactionReceipt receipt = new TransactionExecutor(tx, block, repository, blockStore, SPEC,
                new ProgramInvokeFactoryImpl(), 0).run();
        assertFalse("a contract larger than 24576 bytes must be rejected", receipt.isSuccess());
    }

    @Test
    public void nestedCreateFailureDoesNotAbortCaller() {
        // MSTORE8(0, INVALID); CREATE(value=0, offset=0, size=1); return the pushed zero.
        Bytes runtime = Bytes.fromHexString("60fe600053600160006000f060005260206000f3");
        Program program = new Program(runtime, invoke, SPEC);
        evm.play(program);

        ProgramResult result = program.getResult();
        assertNull(String.valueOf(result.getException()), result.getException());
        assertEquals(0, result.getReturnData().toUnsignedBigInteger().intValue());
    }

    @Test
    public void sstoreClearAddsRefund() {
        // SSTORE(0, 1) without a clear has no refund.
        Program first = new Program(Bytes.fromHexString("6001600055"), invoke, SPEC);
        evm.play(first);
        assertEquals(0, first.getResult().getFutureRefund());

        // SSTORE(0, 1); SSTORE(0, 0) in a fresh frame: EIP-1283 grants a clear refund.
        Program second = new Program(Bytes.fromHexString("60016000556000600055"), invoke, SPEC);
        evm.play(second);
        assertTrue("clearing a slot must grant a refund", second.getResult().getFutureRefund() > 0);
    }
}
