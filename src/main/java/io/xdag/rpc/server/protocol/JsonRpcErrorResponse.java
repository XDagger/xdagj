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
package io.xdag.rpc.server.protocol;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.xdag.rpc.error.JsonRpcError;
import lombok.Getter;

/**
 *
 */
@Getter
public class JsonRpcErrorResponse {
    @JsonProperty("jsonrpc")
    private String jsonrpc = "2.0";

    /**
     * JSON-RPC allows the id to be a string, a number or null. Keeping it as {@link Object}
     * avoids the unboxing NPE that a primitive int caused when the request could not be parsed.
     */
    @JsonProperty("id")
    private Object id;

    @JsonProperty("error")
    private JsonRpcError error;

    public JsonRpcErrorResponse(Object id, JsonRpcError error) {
        this.id = id;
        this.error = error;
    }
}
