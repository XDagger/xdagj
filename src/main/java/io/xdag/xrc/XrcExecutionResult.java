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

package io.xdag.xrc;

import io.xdag.evm.LogInfo;
import org.apache.tuweni.bytes.Bytes;

import java.util.ArrayList;
import java.util.List;

/**
 * Outcome of one contract transaction execution.
 */
public final class XrcExecutionResult {

    private final boolean success;
    private final long gasUsed;
    private final Bytes returnData;
    private final Bytes contractAddress;
    private final String error;
    private final XrcReceipt receipt;

    public XrcExecutionResult(boolean success, long gasUsed, Bytes returnData, Bytes contractAddress,
                              String error, XrcReceipt receipt) {
        this.success = success;
        this.gasUsed = gasUsed;
        this.returnData = returnData == null ? Bytes.EMPTY : returnData;
        this.contractAddress = contractAddress == null ? Bytes.EMPTY : contractAddress;
        this.error = error == null ? "" : error;
        this.receipt = receipt;
    }

    public static XrcExecutionResult failed(String error, XrcReceipt receipt) {
        return new XrcExecutionResult(false, 0, Bytes.EMPTY, Bytes.EMPTY, error, receipt);
    }

    public boolean isSuccess() {
        return success;
    }

    public long getGasUsed() {
        return gasUsed;
    }

    public Bytes getReturnData() {
        return returnData;
    }

    public Bytes getContractAddress() {
        return contractAddress;
    }

    public String getError() {
        return error;
    }

    public XrcReceipt getReceipt() {
        return receipt;
    }

    /**
     * Converts EVM log objects to the persisted representation.
     */
    public static List<XrcLog> toXrcLogs(List<LogInfo> logs) {
        List<XrcLog> result = new ArrayList<>();
        if (logs == null) {
            return result;
        }
        for (LogInfo log : logs) {
            List<Bytes> topics = new ArrayList<>();
            if (log.getTopics() != null) {
                for (io.xdag.evm.DataWord topic : log.getTopics()) {
                    topics.add(topic.getData());
                }
            }
            result.add(new XrcLog(log.getAddress(), topics, log.getData()));
        }
        return result;
    }
}
