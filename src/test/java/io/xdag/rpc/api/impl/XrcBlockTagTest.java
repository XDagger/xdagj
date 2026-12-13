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
package io.xdag.rpc.api.impl;

import io.xdag.Kernel;
import io.xdag.config.Config;
import io.xdag.config.spec.RPCSpec;
import io.xdag.core.Blockchain;
import io.xdag.evm.DataWord;
import io.xdag.rpc.error.JsonRpcError;
import io.xdag.rpc.error.JsonRpcException;
import io.xdag.xrc.XrcEngine;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Block-tag handling of the read-only contract RPC. XDAGJ serves the committed head state, so tags
 * resolving to the head must work and historical tags must fail loudly instead of silently reading
 * head state.
 */
public class XrcBlockTagTest {

    private static final String CONTRACT = "0x1111111111111111111111111111111111111111";

    private XrcEngine engine;
    private XdagApiImpl api;

    @Before
    public void setUp() {
        Kernel kernel = mock(Kernel.class);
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
        when(engine.getStorage(any(), any())).thenReturn(DataWord.ZERO);

        api = new XdagApiImpl(kernel);
    }

    @Test
    public void latestTagsReadTheHeadState() throws Exception {
        for (String tag : new String[] {null, "", "latest", "pending", "safe", "finalized", "10", "0xa"}) {
            assertEquals(Bytes32.ZERO.toHexString(),
                    api.xdag_getContractStorage(CONTRACT, "0x00", tag));
        }
    }

    @Test
    public void historicalTagIsRejectedExplicitly() throws Exception {
        try {
            api.xdag_getContractStorage(CONTRACT, "0x00", "5");
            fail("a historical tag must not be served from the head state");
        } catch (JsonRpcException e) {
            assertEquals(JsonRpcError.ERR_SERVER, e.getCode());
            assertTrue(e.getMessage().contains("historical contract state"));
        }
    }

    @Test
    public void tagAboveHeadIsRejected() throws Exception {
        try {
            api.xdag_getContractStorage(CONTRACT, "0x00", "11");
            fail("a tag above the head must be rejected");
        } catch (JsonRpcException e) {
            assertTrue(e.getMessage().contains("above the chain head"));
        }
    }

    @Test
    public void malformedTagIsRejected() throws Exception {
        try {
            api.xdag_getContractStorage(CONTRACT, "0x00", "tomorrow");
            fail("an unknown tag must be rejected");
        } catch (JsonRpcException e) {
            assertEquals(JsonRpcError.ERR_INVALID_PARAMS, e.getCode());
            assertTrue(e.getMessage().contains("invalid block tag"));
        }
    }
}
