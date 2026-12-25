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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import io.xdag.crypto.hash.HashUtils;
import io.xdag.evm.chainspec.ConstantinopleSpec;
import io.xdag.evm.chainspec.Spec;
import io.xdag.evm.program.Program;
import io.xdag.evm.program.ProgramResult;
import org.apache.tuweni.bytes.Bytes;
import org.junit.Test;

import java.math.BigInteger;

/**
 * Regression tests for the EVM call/precompile and account-code audit findings (C4.2-C4.4).
 */
public class EVMHardeningTest extends TestBase {

    private static final Spec SPEC = new ConstantinopleSpec();

    private final EVM evm = new EVM(SPEC);

    private Program callProgram(DataWord target, long callGas, long value) {
        Program program = new Program(compile("CALL"), invoke, SPEC);
        // Stack layout expected by CALL, top of stack pushed last.
        program.stackPush(DataWord.ZERO); // out size
        program.stackPush(DataWord.ZERO); // out offset
        program.stackPush(DataWord.ZERO); // in size
        program.stackPush(DataWord.ZERO); // in offset
        program.stackPush(DataWord.of(value));
        program.stackPush(target);
        program.stackPush(DataWord.of(callGas));
        return program;
    }

    @Test
    public void precompileOutOfGasPushesExactlyOneZero() {
        Program program = callProgram(DataWord.of(2), 0L, 0L);

        evm.step(program);

        assertEquals(1, program.getStack().size());
        assertEquals(DataWord.ZERO, program.getStack().peek());
    }

    @Test
    public void precompileDispatchUsesLastTwentyBytesOfAddress() {
        // Upper 12 bytes are dirty; only the low 20 bytes (0x02) identify sha256.
        DataWord dirtyAddress = DataWord.of(
                "0100000000000000000000000000000000000000000000000000000000000002");
        Program program = callProgram(dirtyAddress, 100_000L, 0L);

        evm.step(program);

        byte[] returnData = program.getReturnDataBufferData(DataWord.ZERO, DataWord.of(32));
        assertEquals(Bytes.fromHexString(
                        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
                Bytes.wrap(returnData));
    }

    private DataWord codeHashOf(Bytes account) {
        String bytecode = "PUSH20 0x" + account.toUnprefixedHexString() + " EXTCODEHASH";
        Program program = new Program(compile(bytecode), invoke, SPEC);
        evm.step(program);
        evm.step(program);
        return program.stackPop();
    }

    @Test
    public void extCodeHashOfMissingAccountIsZero() {
        assertEquals(DataWord.ZERO, codeHashOf(address(9)));
    }

    @Test
    public void extCodeHashOfEmptyAccountIsZero() {
        track.createAccount(address(9));
        assertEquals(DataWord.ZERO, codeHashOf(address(9)));
    }

    @Test
    public void extCodeHashOfFundedAccountWithoutCodeIsKeccakOfEmpty() {
        track.addBalance(address(9), BigInteger.ONE);
        assertEquals(DataWord.of(HashUtils.keccak256(Bytes.EMPTY)), codeHashOf(address(9)));
    }

    @Test
    public void extCodeHashOfAccountWithCodeIsKeccakOfCode() {
        Bytes code = Bytes.fromHexString("6001600155");
        track.saveCode(address(9), code);
        assertEquals(DataWord.of(HashUtils.keccak256(code)), codeHashOf(address(9)));
    }

    @Test
    public void revertReturnDataIsPreserved() {
        Bytes target = address(9);
        // MSTORE(0, 1); REVERT(0, 32)
        track.saveCode(target, Bytes.fromHexString("600160005260206000fd"));
        Program caller = new Program(Bytes.EMPTY, invoke, SPEC);

        ProgramResult result = caller.callContract(OpCode.CALL, 100_000L, DataWord.of(target),
                DataWord.ZERO, DataWord.ZERO, DataWord.ZERO, DataWord.ZERO, DataWord.ZERO);

        assertTrue(result.isRevert());
        assertEquals(32, result.getReturnData().size());
        assertEquals(BigInteger.ONE, result.getReturnData().toUnsignedBigInteger());
    }

    @Test
    public void opcodesFromLaterForksAreInvalidInsteadOfZeroGasNoOps() {
        // CHAINID (0x46), SELFBALANCE (0x47) and BASEFEE (0x48) exist in the opcode table but
        // are outside the frozen Byzantium + Constantinople instruction set. They must fail
        // deterministically; a silent zero-gas no-op would leave the program counter unchanged.
        for (int code : new int[] {0x46, 0x47, 0x48}) {
            Program program = new Program(Bytes.of(code), invoke, SPEC);
            try {
                evm.step(program);
                fail("opcode 0x" + Integer.toHexString(code) + " must be rejected");
            } catch (RuntimeException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().toLowerCase().contains("invalid"));
            }
            assertTrue("the program must be stopped after an invalid opcode", program.isStopped());
            assertEquals("an invalid opcode consumes all gas", 0L, program.getGasLeft());
        }
    }
}
