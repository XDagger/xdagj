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

import io.xdag.evm.chainspec.Spec;
import io.xdag.evm.program.Program;
import io.xdag.evm.program.exception.OutOfGasException;
import io.xdag.evm.program.exception.StaticCallModificationException;
import io.xdag.evm.program.invoke.ProgramInvokeImpl;
import org.apache.tuweni.bytes.Bytes;
import org.junit.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Regression tests for the XRC-05, XRC-07 and XRC-12 EVM audit findings.
 */
public class EVMXrcFixesTest extends TestBase {

    private final EVM evm = new EVM();

    /**
     * Executes a single CALL opcode with the given target and value and returns the gas used by
     * the call frame, so the account-creation surcharge can be asserted without executing an
     * external contract.
     */
    private long callGasUsed(Bytes target, BigInteger callValue) {
        Program callProgram = new Program(compile("CALL"), invoke);

        // Stack layout expected by CALL, top of stack pushed last:
        // gas, code address, value, in offset, in size, out offset, out size.
        callProgram.stackPush(DataWord.ZERO); // out size
        callProgram.stackPush(DataWord.ZERO); // out offset
        callProgram.stackPush(DataWord.ZERO); // in size
        callProgram.stackPush(DataWord.ZERO); // in offset
        callProgram.stackPush(DataWord.of(callValue));
        callProgram.stackPush(DataWord.of(target));
        callProgram.stackPush(DataWord.ZERO); // requested gas

        evm.step(callProgram);
        return callProgram.getGasUsed();
    }

    private long suicideGasUsed(Bytes beneficiary) {
        Program suicideProgram = new Program(compile("SUICIDE"), invoke);
        suicideProgram.stackPush(DataWord.of(beneficiary));

        evm.step(suicideProgram);
        return suicideProgram.getGasUsed();
    }

    private ProgramInvokeImpl staticInvoke() {
        return new ProgramInvokeImpl(
                DataWord.of(address),
                DataWord.of(origin),
                DataWord.of(caller),
                gas,
                DataWord.of(gasPrice),
                DataWord.of(value),
                data,
                DataWord.of(prevHash),
                DataWord.of(coinbase),
                DataWord.of(timestamp),
                DataWord.of(number),
                DataWord.of(difficulty),
                DataWord.of(gasLimit),
                track,
                originalTrack,
                blockStore,
                callDepth,
                true);
    }

    private static String logBytecode(int topics) {
        StringBuilder code = new StringBuilder("PUSH1 0x00 PUSH1 0x00 ");
        for (int i = 0; i < topics; i++) {
            code.append("PUSH1 0x00 ");
        }
        return code.append("LOG").append(topics).toString();
    }

    private static boolean callsSystemExit(Path path) {
        try {
            return Files.readString(path).contains("System.exit");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // XRC-05: a value-bearing CALL to a dead account must pay the 25,000 gas surcharge.
    @Test
    public void testCallWithValueToDeadAccountChargesNewAccountGas() {
        repository.addBalance(address, BigInteger.valueOf(1_000_000L));

        Bytes deadAccount = address(10);
        Bytes aliveAccount = address(11);
        repository.addBalance(aliveAccount, BigInteger.ONE);

        long deadAccountGas = callGasUsed(deadAccount, BigInteger.ONE);
        long aliveAccountGas = callGasUsed(aliveAccount, BigInteger.ONE);

        assertEquals(Spec.DEFAULT.getFeeSchedule().getNEW_ACCT_CALL(), deadAccountGas - aliveAccountGas);
    }

    // XRC-05: a zero-value CALL must not pay the new account surcharge, even for a dead target.
    @Test
    public void testCallWithoutValueToDeadAccountDoesNotChargeNewAccountGas() {
        repository.addBalance(address, BigInteger.valueOf(1_000_000L));

        Bytes deadAccount = address(12);
        Bytes aliveAccount = address(13);
        repository.addBalance(aliveAccount, BigInteger.ONE);

        assertEquals(callGasUsed(aliveAccount, BigInteger.ZERO), callGasUsed(deadAccount, BigInteger.ZERO));
    }

    // XRC-05: an account with a nonce or with code is not dead.
    @Test
    public void testCallToAccountWithNonceOrCodeIsNotDead() {
        repository.addBalance(address, BigInteger.valueOf(1_000_000L));

        Bytes balanceAccount = address(14);
        repository.addBalance(balanceAccount, BigInteger.ONE);
        Bytes nonceAccount = address(15);
        repository.setNonce(nonceAccount, 1);
        Bytes codeAccount = address(16);
        repository.saveCode(codeAccount, compile("STOP"));

        long baseline = callGasUsed(balanceAccount, BigInteger.ONE);
        assertEquals(baseline, callGasUsed(nonceAccount, BigInteger.ONE));
        assertEquals(baseline, callGasUsed(codeAccount, BigInteger.ONE));
    }

    // XRC-05: SELFDESTRUCT to a dead beneficiary pays the surcharge when value is transferred.
    @Test
    public void testSuicideToDeadAccountWithBalanceChargesNewAccountGas() {
        repository.addBalance(address, BigInteger.TEN);

        long gasUsed = suicideGasUsed(address(20));

        long expected = Spec.DEFAULT.getFeeSchedule().getSUICIDE()
                + Spec.DEFAULT.getFeeSchedule().getNEW_ACCT_SUICIDE();
        assertEquals(expected, gasUsed);
    }

    // XRC-05: SELFDESTRUCT with no balance to transfer does not pay the surcharge.
    @Test
    public void testSuicideToDeadAccountWithoutBalanceDoesNotChargeNewAccountGas() {
        long gasUsed = suicideGasUsed(address(21));

        assertEquals(Spec.DEFAULT.getFeeSchedule().getSUICIDE(), gasUsed);
    }

    // XRC-12: LOG0-LOG4 must be rejected in a static context.
    @Test
    public void testLogIsRejectedInStaticContext() {
        for (int topics = 0; topics <= 4; topics++) {
            Program logProgram = new Program(compile(logBytecode(topics)), staticInvoke());
            EVM staticEvm = new EVM();

            try {
                while (!logProgram.isStopped()) {
                    staticEvm.step(logProgram);
                }
            } catch (StaticCallModificationException expected) {
                assertTrue("LOG" + topics + " must stop the program", logProgram.isStopped());
                assertEquals("LOG" + topics + " must consume all gas", 0L, logProgram.getGasLeft());
                continue;
            }

            fail("LOG" + topics + " must throw StaticCallModificationException in a static context");
        }
    }

    // XRC-07: a JVM stack overflow must fail the EVM frame instead of terminating the JVM.
    @Test
    public void testStackOverflowIsHandledAsDeterministicFailure() {
        Program failingProgram = new Program(compile("STOP"), invoke) {
            private boolean firstCall = true;

            @Override
            public boolean isStopped() {
                if (firstCall) {
                    firstCall = false;
                    throw new StackOverflowError("simulated JVM stack overflow");
                }
                return super.isStopped();
            }
        };
        failingProgram.getResult().addFutureRefund(12_345L);

        evm.play(failingProgram);

        assertTrue("the frame must be stopped", failingProgram.isStopped());
        assertTrue("the frame must record a deterministic EVM exception",
                failingProgram.getResult().getException() instanceof OutOfGasException);
        assertEquals("all gas of the frame must be consumed", 0L, failingProgram.getGasLeft());
        assertEquals("pending refunds must be dropped", 0L, failingProgram.getResult().getFutureRefund());
    }

    // XRC-07: no System.exit may remain anywhere in the EVM sources.
    @Test
    public void testEvmSourcesDoNotCallSystemExit() throws IOException {
        Path evmSourceDir = Paths.get("src/main/java/io/xdag/evm");
        assertTrue("EVM source directory not found: " + evmSourceDir.toAbsolutePath(),
                Files.isDirectory(evmSourceDir));

        try (Stream<Path> sources = Files.walk(evmSourceDir)) {
            List<Path> offenders = sources
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(EVMXrcFixesTest::callsSystemExit)
                    .collect(Collectors.toList());
            assertTrue("System.exit must not be used in EVM code: " + offenders, offenders.isEmpty());
        }
    }
}
