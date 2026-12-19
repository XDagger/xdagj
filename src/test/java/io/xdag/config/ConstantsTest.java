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

package io.xdag.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;

import io.xdag.core.XUnit;

import org.apache.tuweni.units.bigints.UInt64;
import org.junit.Test;

public class ConstantsTest {

    @Test
    public void clientVersionIsAvailableWithoutTheLauncherSystemProperty() {
        assertNotNull(Constants.CLIENT_VERSION);
        assertFalse(Constants.CLIENT_VERSION.isBlank());
    }

    @Test
    public void testMainStartAmount() {
        Config config = new MainnetConfig();
        UInt64 startAmount = UInt64.valueOf(1L << 42);
        UInt64 apolloStartAmount = UInt64.valueOf(1L << 39);
        assertEquals(config.getMainStartAmount().toXAmount().toLong(), startAmount.toLong());
        assertEquals(config.getApolloForkAmount().toXAmount().toLong(), apolloStartAmount.toLong());
        assertEquals("1024.0", config.getMainStartAmount().toDecimal(1, XUnit.XDAG).toString());
        assertEquals("128.0", config.getApolloForkAmount().toDecimal(1, XUnit.XDAG).toString());
    }

}
