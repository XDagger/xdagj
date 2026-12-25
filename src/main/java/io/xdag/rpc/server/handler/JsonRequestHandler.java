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
package io.xdag.rpc.server.handler;

import io.xdag.rpc.model.request.TransactionRequest;
import io.xdag.rpc.error.JsonRpcException;
import io.xdag.rpc.api.XdagApi;
import io.xdag.rpc.server.protocol.JsonRpcRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.Set;

import static io.xdag.rpc.server.handler.JsonRpcHandler.MAPPER;

@Slf4j
@RequiredArgsConstructor
public class JsonRequestHandler implements JsonRpcRequestHandler {
    private static final Set<String> SUPPORTED_METHODS = Set.of(
            "xdag_getBlockByHash",
            "xdag_getBlockByNumber",
            "xdag_blockNumber",
            "xdag_coinbase",
            "xdag_getBalance",
            "xdag_getTransactionNonce",
            "xdag_getAverageFee",
            "xdag_getTotalBalance",
            "xdag_getStatus",
            "xdag_personal_sendTransaction",
            "xdag_personal_sendSafeTransaction",
            "xdag_personal_sendSafeTransactionWithVariableFee",
            "xdag_sendRawTransaction",
            "xdag_netConnectionList",
            "xdag_netType",
            "xdag_getRewardByNumber",
            "xdag_syncing",
            "xdag_protocolVersion",
            "xdag_getBlocksByNumber",
            "xdag_getTransactionByHash",
            "xdag_getBalanceByNumber",
            "xdag_poolConfig",
            "xdag_xrcStatus",
            "xdag_getContractCode",
            "xdag_getContractStorage",
            "xdag_getContractAccount",
            "xdag_callContract",
            "xdag_getXrcReceipt",
            "xdag_estimateContractGas",
            "xdag_personal_deployContract",
            "xdag_personal_callContract",
            "xdag_gasPrice"
    );

    private final XdagApi xdagApi;

    @Override
    public Object handle(JsonRpcRequest request) throws JsonRpcException {
        if (request == null) {
            throw JsonRpcException.invalidParams("Request cannot be null");
        }

        String method = request.getMethod();
        Object[] params = request.getParams();

        try {
            return switch (method) {
                case "xdag_getBlockByHash" -> {
                    validateParams(params, "Missing block hash parameter");
                    if (params.length == 2) {
                        if (params[1] == null || params[1].toString().trim().isEmpty()) {
                            params[1] = "0";
                        }
                        yield xdagApi.xdag_getBlockByHash(params[0].toString(), Integer.parseInt(params[1].toString()));
                    } else if (params.length == 3) {
                        if (params[1] == null || params[1].toString().trim().isEmpty()) {
                            params[1] = "0";
                        }
                        if (params[2] == null || params[2].toString().trim().isEmpty()) {
                            params[2] = "0";
                        }
                        yield xdagApi.xdag_getBlockByHash(params[0].toString(), Integer.parseInt(params[1].toString()), Integer.parseInt(params[2].toString()));
                    } else if (params.length == 4) {
                        if (params[1] == null || params[1].toString().trim().isEmpty()) {
                            params[1] = "0";
                        }
                        yield xdagApi.xdag_getBlockByHash(params[0].toString(), Integer.parseInt(params[1].toString()), params[2].toString(), params[3].toString());
                    } else if (params.length == 5) {
                        if (params[1] == null || params[1].toString().trim().isEmpty()) {
                            params[1] = "0";
                        }
                        if (params[4] == null || params[4].toString().trim().isEmpty()) {
                            params[4] = "0";
                        }
                        yield xdagApi.xdag_getBlockByHash(params[0].toString(), Integer.parseInt(params[1].toString()), params[2].toString(), params[3].toString(), Integer.parseInt(params[4].toString()));
                    } else {
                        throw JsonRpcException.invalidParams("Invalid number of parameters for xdag_getBlockByHash");
                    }
                }
                case "xdag_getBlockByNumber" -> {
                    validateParams(params, "Missing block number parameter");
                    if (params.length == 2) {
                        if (params[1] == null || params[1].toString().trim().isEmpty()) {
                            params[1] = "0";
                        }
                        yield xdagApi.xdag_getBlockByNumber(params[0].toString(), Integer.parseInt(params[1].toString()));
                    } else if (params.length == 3) {
                        if (params[1] == null || params[1].toString().trim().isEmpty()) {
                            params[1] = "0";
                        }
                        if (params[2] == null || params[2].toString().trim().isEmpty()) {
                            params[2] = "0";
                        }
                        yield xdagApi.xdag_getBlockByNumber(params[0].toString(), Integer.parseInt(params[1].toString()), Integer.parseInt(params[2].toString()));
                    } else {
                        throw JsonRpcException.invalidParams("Invalid number of parameters for xdag_getBlockByNumber");
                    }
                }
                case "xdag_blockNumber" -> xdagApi.xdag_blockNumber();
                case "xdag_coinbase" -> xdagApi.xdag_coinbase();
                case "xdag_getBalance" -> {
                    validateParams(params, "Missing address parameter");
                    yield xdagApi.xdag_getBalance(params[0].toString());
                }
                case "xdag_getTransactionNonce" -> {
                    validateParams(params, "Missing address parameter");
                    yield xdagApi.xdag_getTransactionNonce(params[0].toString());
                }
                case "xdag_getAverageFee" -> xdagApi.xdag_getAverageFee();
                case "xdag_getTotalBalance" -> xdagApi.xdag_getTotalBalance();
                case "xdag_getStatus" -> xdagApi.xdag_getStatus();
                case "xdag_netConnectionList" -> xdagApi.xdag_netConnectionList();
                case "xdag_netType" -> xdagApi.xdag_netType();
                case "xdag_getRewardByNumber" -> {
                    validateParams(params, "Missing block number parameter");
                    yield xdagApi.xdag_getRewardByNumber(params[0].toString());
                }
                case "xdag_sendRawTransaction" -> {
                    validateParams(params, "Missing raw data parameter");
                    yield xdagApi.xdag_sendRawTransaction(params[0].toString());
                }
                case "xdag_personal_sendTransaction" -> {
                    validateParams(params, "Missing transaction request parameter");
                    rejectPassphrase(params, 1);
                    TransactionRequest txRequest = MAPPER.convertValue(params[0], TransactionRequest.class);
                    validateTransactionRequest(txRequest, false, false);
                    yield xdagApi.xdag_personal_sendTransaction(txRequest, "");
                }
                case "xdag_personal_sendSafeTransaction" -> {
                    validateParams(params, "Missing transaction request parameter");
                    rejectPassphrase(params, 1);
                    TransactionRequest txRequest = MAPPER.convertValue(params[0], TransactionRequest.class);
                    validateTransactionRequest(txRequest, true, false);
                    yield xdagApi.xdag_personal_sendSafeTransaction(txRequest, "");
                }
                case "xdag_personal_sendSafeTransactionWithVariableFee" -> {
                    validateParams(params, "Missing transaction request parameter");
                    rejectPassphrase(params, 1);
                    TransactionRequest txRequest = MAPPER.convertValue(params[0], TransactionRequest.class);
                    validateTransactionRequest(txRequest, true, true);
                    yield xdagApi.xdag_personal_sendSafeTransactionWithVariableFee(txRequest, "");
                }
                case "xdag_syncing" -> xdagApi.xdag_syncing();
                case "xdag_protocolVersion" -> xdagApi.xdag_protocolVersion();
                case "xdag_getBlocksByNumber" -> {
                    validateParams(params, "Missing block number parameter");
                    yield xdagApi.xdag_getBlocksByNumber(params[0].toString());
                }
                case "xdag_getTransactionByHash" -> {
                    validateParams(params, "Missing transaction hash parameter");
                    if (params.length < 2) {
                        throw JsonRpcException.invalidParams("Missing page parameter");
                    }
                    yield xdagApi.xdag_getTransactionByHash(params[0].toString(), Integer.parseInt(params[1].toString()));
                }
                case "xdag_getBalanceByNumber" -> {
                    validateParams(params, "Missing block number parameter");
                    yield xdagApi.xdag_getBalanceByNumber(params[0].toString());
                }
                case "xdag_poolConfig" -> xdagApi.xdag_poolConfig();
                case "xdag_xrcStatus" -> xdagApi.xdag_xrcStatus();
                case "xdag_getContractCode" -> {
                    validateParams(params, "Missing contract address parameter");
                    yield xdagApi.xdag_getContractCode(params[0].toString());
                }
                case "xdag_getContractStorage" -> {
                    validateParams(params, "Missing contract address parameter");
                    if (params.length < 2 || params[1] == null) {
                        throw JsonRpcException.invalidParams("Missing storage slot parameter");
                    }
                    yield xdagApi.xdag_getContractStorage(params[0].toString(), params[1].toString(),
                            optionalString(params, 2));
                }
                case "xdag_getContractAccount" -> {
                    validateParams(params, "Missing contract address parameter");
                    yield xdagApi.xdag_getContractAccount(params[0].toString(), optionalString(params, 1));
                }
                case "xdag_callContract" -> {
                    if (params == null || params.length < 2 || params[1] == null
                            || params[1].toString().trim().isEmpty()) {
                        throw JsonRpcException.invalidParams("Missing contract address parameter");
                    }
                    yield xdagApi.xdag_callContract(
                            params[0] == null ? null : params[0].toString(),
                            params[1] == null ? null : params[1].toString(),
                            params.length > 2 && params[2] != null ? params[2].toString() : "",
                            params.length > 3 && params[3] != null ? params[3].toString() : "",
                            params.length > 4 && params[4] != null ? params[4].toString() : "0",
                            optionalString(params, 5));
                }
                case "xdag_getXrcReceipt" -> {
                    validateParams(params, "Missing transaction hash parameter");
                    yield xdagApi.xdag_getXrcReceipt(params[0].toString());
                }
                case "xdag_personal_deployContract" -> {
                    if (params == null || params.length < 1 || params[0] == null) {
                        throw JsonRpcException.invalidParams("Missing init code");
                    }
                    rejectPassphrase(params, 4);
                    yield xdagApi.xdag_personal_deployContract(params[0].toString(),
                            params.length > 1 && params[1] != null ? params[1].toString() : "",
                            params.length > 2 && params[2] != null ? params[2].toString() : "0",
                            params.length > 3 && params[3] != null ? params[3].toString() : "0",
                            "");
                }
                case "xdag_personal_callContract" -> {
                    if (params == null || params.length < 1 || params[0] == null) {
                        throw JsonRpcException.invalidParams("Missing contract address");
                    }
                    rejectPassphrase(params, 5);
                    yield xdagApi.xdag_personal_callContract(params[0].toString(),
                            params.length > 1 && params[1] != null ? params[1].toString() : "",
                            params.length > 2 && params[2] != null ? params[2].toString() : "",
                            params.length > 3 && params[3] != null ? params[3].toString() : "0",
                            params.length > 4 && params[4] != null ? params[4].toString() : "0",
                            "");
                }
                case "xdag_gasPrice" -> xdagApi.xdag_gasPrice();
                case "xdag_estimateContractGas" -> {
                    if (params == null || params.length < 2 || params[1] == null
                            || params[1].toString().trim().isEmpty()) {
                        throw JsonRpcException.invalidParams("Missing contract address parameter");
                    }
                    yield xdagApi.xdag_estimateContractGas(
                            params[0] == null ? null : params[0].toString(),
                            params[1] == null ? null : params[1].toString(),
                            params.length > 2 && params[2] != null ? params[2].toString() : "",
                            params.length > 3 && params[3] != null ? params[3].toString() : "0");
                }

                default -> throw JsonRpcException.methodNotFound(method);
            };
        } catch (JsonRpcException e) {
            throw e;
        } catch (Exception e) {
            // Keep the wire message stable: exception text can contain database keys, file paths
            // or payload bytes and must not be exposed to remote callers.
            log.error("Error handling request: {}", e.getMessage(), e);
            throw JsonRpcException.internalError("Internal error");
        }
    }

    private String optionalString(Object[] params, int index) {
        return params != null && params.length > index && params[index] != null
                ? params[index].toString() : null;
    }

    /**
     * Personal methods no longer accept a wallet passphrase. The node wallet must be unlocked
     * locally by its operator; a passphrase sent over JSON would be stored in logs, browser
     * history and proxy caches.
     */
    private void rejectPassphrase(Object[] params, int index) throws JsonRpcException {
        if (params.length > index && params[index] != null
                && !params[index].toString().trim().isEmpty()) {
            throw JsonRpcException.invalidParams("wallet passphrases must not be sent over RPC; "
                    + "unlock the node wallet locally");
        }
    }

    private void validateParams(Object[] params, String message) throws JsonRpcException {
        if (params == null || params.length == 0 || params[0] == null || params[0].toString().trim().isEmpty()) {
            throw JsonRpcException.invalidParams(message);
        }
    }

    private void validatePageParam(Object param) throws JsonRpcException {
        if (param == null) {
            throw JsonRpcException.invalidParams("Page number cannot be null");
        }
        try {
            int page = Integer.parseInt(param.toString());
            if (page < 0) {
                throw JsonRpcException.invalidParams("Page number must be greater than 0");
            }
        } catch (NumberFormatException e) {
            throw JsonRpcException.invalidParams("Invalid page number format");
        }
    }

    private void validatePageSizeParam(Object param) throws JsonRpcException {
        if (param == null) {
            throw JsonRpcException.invalidParams("Page size cannot be null");
        }
        try {
            int pageSize = Integer.parseInt(param.toString());
            if (pageSize < 1 || pageSize > 100) {
                throw JsonRpcException.invalidParams("Page size must be between 1 and 100");
            }
        } catch (NumberFormatException e) {
            throw JsonRpcException.invalidParams("Invalid page size format");
        }
    }

    private void validateTimeParam(Object param, String message) throws JsonRpcException {
        if (param == null || param.toString().trim().isEmpty()) {
            throw JsonRpcException.invalidParams(message);
        }
        // Time format validation could be added here if needed
    }

    private void validateTransactionRequest(TransactionRequest request, Boolean hasTxNonce, Boolean hasVariableFee) throws JsonRpcException {
        if (request == null) {
            throw JsonRpcException.invalidParams("Transaction request cannot be null");
        }
        if (request.getTo() == null || request.getTo().trim().isEmpty()) {
            throw JsonRpcException.invalidParams("Recipient address cannot be null or empty");
        }
        if (request.getValue() == null || request.getValue().trim().isEmpty()) {
            throw JsonRpcException.invalidParams("Transaction value cannot be null or empty");
        }
        try {
            double value = Double.parseDouble(request.getValue());
            if (value <= 0) {
                throw JsonRpcException.invalidParams("Transaction value must be greater than 0");
            }
        } catch (NumberFormatException e) {
            throw JsonRpcException.invalidParams("Invalid transaction value format");
        }
        if (hasTxNonce && (request.getNonce() == null || request.getNonce().trim().isEmpty() || !request.getNonce().matches("^[0-9]+$"))) {
            throw JsonRpcException.invalidParams("Transaction nonce cannot be empty and must be positive number");
        }
        if (hasVariableFee && (request.getFee() == null || request.getFee().trim().isEmpty() || !request.getFee().matches("^[0-9]+(\\.[0-9]+)?$"))) {
            throw JsonRpcException.invalidParams("Transaction fee cannot be empty and must be non negative");
        }
    }

    @Override
    public boolean supportsMethod(String methodName) {
        return methodName != null && SUPPORTED_METHODS.contains(methodName);
    }
}
