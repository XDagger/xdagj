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

package io.xdag.net;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import io.xdag.config.DevnetConfig;
import io.xdag.net.message.Message;
import io.xdag.net.message.MessageCode;
import io.xdag.net.message.p2p.PingMessage;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class XdagMessageHandlerTest {

    @Test
    public void fragmentedPingRoundTrips() throws Exception {
        XdagMessageHandler handler = new XdagMessageHandler(new DevnetConfig());

        List<Object> frames = new ArrayList<>();
        handler.encode(null, new PingMessage(), frames);
        assertTrue("encoding must produce at least one frame", !frames.isEmpty());

        List<Object> messages = new ArrayList<>();
        for (Object frame : frames) {
            handler.decode(null, (Frame) frame, messages);
        }

        assertEquals(1, messages.size());
        assertEquals(MessageCode.PING, ((Message) messages.getFirst()).getCode());
    }

    @Test(expected = IOException.class)
    public void rejectsMoreThanTheMaximumNumberOfIncompletePackets() throws Exception {
        XdagMessageHandler handler = new XdagMessageHandler(new DevnetConfig());

        for (int packetId = 0; packetId < 16; packetId++) {
            Frame partial = new Frame(Frame.VERSION, Frame.COMPRESS_NONE, MessageCode.PING.toByte(),
                    packetId, 8, 4, new byte[4]);
            handler.decode(null, partial, new ArrayList<>());
        }

        Frame oneTooMany = new Frame(Frame.VERSION, Frame.COMPRESS_NONE, MessageCode.PING.toByte(),
                16, 8, 4, new byte[4]);
        handler.decode(null, oneTooMany, new ArrayList<>());
    }
}
