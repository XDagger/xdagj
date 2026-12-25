/*
 * The MIT License (MIT)
 *
 * Copyright (c) 2020-2030 The XdagJ Developers
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy of this software
 * and associated documentation files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use, copy, modify, merge, publish,
 * distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all copies or
 * substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING
 * BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
 * DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */

package io.xdag.rpc.api.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.xdag.Kernel;
import io.xdag.Wallet;
import io.xdag.config.Config;
import io.xdag.config.spec.RPCSpec;
import io.xdag.core.Blockchain;
import io.xdag.crypto.SampleKeys;
import io.xdag.crypto.keys.ECKeyPair;
import io.xdag.db.AddressStore;
import io.xdag.rpc.error.JsonRpcError;
import io.xdag.rpc.error.JsonRpcException;
import io.xdag.xrc.XrcEngine;
import io.xdag.xrc.XrcExecutionResult;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.units.bigints.UInt64;
import org.junit.Before;
import org.junit.Test;

/**
 * Contract RPC input errors must be reported as JSON-RPC invalid params, and execution failures
 * during gas estimation must be reported as a server error instead of an opaque internal error.
 */
public class XrcRpcErrorsTest {

    private static final String CONTRACT = "0x1111111111111111111111111111111111111111";

    private Kernel kernel;
    private XrcEngine engine;
    private XdagApiImpl api;

    @Before
    public void setUp() {
        kernel = mock(Kernel.class);
        Config config = mock(Config.class);
        RPCSpec rpcSpec = mock(RPCSpec.class);
        Blockchain blockchain = mock(Blockchain.class);
        engine = mock(XrcEngine.class);

        when(kernel.getConfig()).thenReturn(config);
        when(config.getRPCSpec()).thenReturn(rpcSpec);
        when(rpcSpec.isRpcHttpEnabled()).thenReturn(false);
        when(kernel.getBlockchain()).thenReturn(blockchain);
        when(blockchain.getLatestMainBlockNumber()).thenReturn(10L);
        when(kernel.getXrcEngine()).thenReturn(engine);
        when(engine.isStateCorrupted()).thenReturn(false);
        when(engine.getMaxGasLimit()).thenReturn(10_000_000L);

        api = new XdagApiImpl(kernel);
    }

    @Test
    public void estimateRejectsRevertingCallWithServerError() {
        when(engine.call(any(), any(), any(), anyLong(), anyLong(), eq(false), anyLong()))
                .thenReturn(new XrcExecutionResult(false, 1_000, Bytes.EMPTY, Bytes.EMPTY,
                        "execution reverted", null));

        try {
            api.xdag_estimateContractGas("", CONTRACT, "0x", "0");
            fail("a failed estimate must not be reported as a successful estimate");
        } catch (JsonRpcException e) {
            assertEquals(JsonRpcError.ERR_SERVER, e.getCode());
            assertTrue(e.getMessage().contains("execution reverted"));
        }
    }

    @Test
    public void callRejectsMalformedContractAddress() {
        assertInvalidParams(() -> api.xdag_callContract("", "0x1234", "", "100000", "0"),
                "invalid address");
    }

    @Test
    public void callRejectsMalformedCalldata() {
        assertInvalidParams(() -> api.xdag_callContract("", CONTRACT, "0xzz", "100000", "0"),
                "call data hex");
    }

    @Test
    public void storageRejectsMalformedSlot() {
        assertInvalidParams(() -> api.xdag_getContractStorage(CONTRACT, "0xzz", null),
                "storage key hex");
    }

    @Test
    public void receiptRejectsMalformedTransactionHash() {
        assertInvalidParams(() -> api.xdag_getXrcReceipt("0x1234"), "transaction hash");
    }

    @Test
    public void deployRejectsMalformedInitCode() {
        Wallet wallet = mock(Wallet.class);
        AddressStore addressStore = mock(AddressStore.class);
        ECKeyPair key = ECKeyPair.fromPrivateKey(SampleKeys.SRIVATE_KEY);
        when(kernel.getWallet()).thenReturn(wallet);
        when(wallet.isUnlocked()).thenReturn(true);
        when(wallet.getDefKey()).thenReturn(key);
        when(kernel.getAddressStore()).thenReturn(addressStore);
        when(addressStore.getTxQuantity(any(byte[].class))).thenReturn(UInt64.ZERO);

        assertInvalidParams(() -> api.xdag_personal_deployContract("0xzz", "1000000", "250", "0", ""),
                "init code hex");
    }

    private static void assertInvalidParams(Runnable call, String expectedMessage) {
        try {
            call.run();
            fail("invalid input must be rejected");
        } catch (JsonRpcException e) {
            assertEquals(JsonRpcError.ERR_INVALID_PARAMS, e.getCode());
            assertTrue(e.getMessage().contains(expectedMessage));
        }
    }
}
