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

package io.xdag.rpc.api;

import io.xdag.core.XdagLifecycle;
import io.xdag.crypto.exception.AddressFormatException;
import io.xdag.rpc.model.response.*;
import io.xdag.rpc.model.request.TransactionRequest;

import java.util.List;

/**
 * XdagApi interface provides RPC methods for interacting with the XDAG blockchain.
 * It extends XdagLifecycle to manage the lifecycle of the API service.
 */
public interface XdagApi extends XdagLifecycle {

    BlockResponse xdag_getTransactionByHash(String hash, int page);

    String xdag_getBalanceByNumber(String bnOrId);

    ConfigResponse xdag_poolConfig();


    String xdag_protocolVersion();

    /**
     * Get block information by its hash.
     *
     * @param hash Block hash
     * @param page Page number for pagination
     * @return Block information response
     */
    BlockResponse xdag_getBlockByHash(String hash, int page);

    /**
     * Get block information by its hash with custom page size.
     *
     * @param hash Block hash
     * @param page Page number for pagination
     * @param pageSize Number of items per page
     * @return Block information response
     */
    BlockResponse xdag_getBlockByHash(String hash, int page, int pageSize);

    /**
     * Get block information by its hash within a time range.
     *
     * @param hash Block hash
     * @param page Page number for pagination
     * @param startTime Start time for filtering
     * @param endTime End time for filtering
     * @return Block information response
     */
    BlockResponse xdag_getBlockByHash(String hash, int page, String startTime, String endTime);

    /**
     * Get block information by its hash within a time range with custom page size.
     *
     * @param hash Block hash
     * @param page Page number for pagination
     * @param startTime Start time for filtering
     * @param endTime End time for filtering
     * @param pageSize Number of items per page
     * @return Block information response
     */
    BlockResponse xdag_getBlockByHash(String hash, int page, String startTime, String endTime, int pageSize);

    /**
     * Get block information by its number or ID.
     *
     * @param bnOrId Block number or ID
     * @param page Page number for pagination
     * @return Block information response
     */
    BlockResponse xdag_getBlockByNumber(String bnOrId, int page);

    /**
     * Get block information by its number or ID with custom page size.
     *
     * @param bnOrId Block number or ID
     * @param page Page number for pagination
     * @param pageSize Number of items per page
     * @return Block information response
     */
    BlockResponse xdag_getBlockByNumber(String bnOrId, int page, int pageSize);

    List<BlockResponse> xdag_getBlocksByNumber(String bnOrId);

    /**
     * Get the current block number of the XDAG blockchain.
     *
     * @return Current block number as string
     */
    String xdag_blockNumber();

    /**
     * Get the coinbase address of the node.
     *
     * @return Coinbase address as string
     */
    String xdag_coinbase();

    /**
     * Get the balance of a specific address.
     *
     * @param address XDAG address
     * @return Balance as string
     */
    String xdag_getBalance(String address) throws AddressFormatException;

    /**
     * Get the transaction nonce of a specific address.
     *
     * @param address XDAG address
     * @return Transaction nonce as string
     */
    String xdag_getTransactionNonce(String address) throws AddressFormatException;

    /**
     * Get the average fee of transactions packaged in the latest 64 main blocks.
     *
     * @return Average fee as string
     */
    String xdag_getAverageFee();

    /**
     * Get the total balance of the node.
     *
     * @return Total balance as string
     */
    String xdag_getTotalBalance();

    /**
     * Get the current status of the XDAG node.
     *
     * @return Node status information
     */
    XdagStatusResponse xdag_getStatus();

    /**
     * Send a transaction using the personal account.
     *
     * @param request Transaction request details
     * @param passphrase Passphrase for account unlocking
     * @return Transaction process response
     */
    ProcessResponse xdag_personal_sendTransaction(TransactionRequest request, String passphrase);

    /**
     * Send a transaction with transaction nonce using the personal account.
     *
     * @param request Transaction request details
     * @param passphrase Passphrase for account unlocking
     * @return Transaction process response
     */
    ProcessResponse xdag_personal_sendSafeTransaction(TransactionRequest request, String passphrase);

    /**
     * Send a transaction with transaction nonce and transaction fee using the personal account.
     *
     * @param request Transaction request details
     * @param passphrase Passphrase for account unlocking
     * @return Transaction process response
     */
    ProcessResponse xdag_personal_sendSafeTransactionWithVariableFee(TransactionRequest request, String passphrase);

    /**
     * Get the reward amount for a specific block.
     *
     * @param bnOrId Block number or ID
     * @return Reward amount as string
     */
    String xdag_getRewardByNumber(String bnOrId);

    /**
     * Send a raw transaction to the network.
     *
     * @param rawData Raw transaction data
     * @return Transaction hash as string
     */
    String xdag_sendRawTransaction(String rawData);

    /**
     * Get the list of network connections.
     *
     * @return List of network connection information
     * @throws Exception if there's an error retrieving the connections
     */
    List<NetConnResponse> xdag_netConnectionList() throws Exception;

    /**
     * Get the network type (mainnet, testnet, or devnet).
     *
     * @return Network type as string
     */
    String xdag_netType();

    Object xdag_syncing();

    // ------------------------------------------------------------------
    // XRC smart contracts
    // ------------------------------------------------------------------

    /**
     * Returns the smart contract subsystem status: activation height, chain id, EVM version,
     * state digest and payload limits.
     */
    java.util.Map<String, Object> xdag_xrcStatus();

    /**
     * Returns the deployed code of a contract as a hex string (empty when the address holds no
     * code).
     */
    String xdag_getContractCode(String address) throws AddressFormatException;

    /**
     * Returns the 32-byte storage slot of a contract as a hex string (zero when unset).
     */
    String xdag_getContractStorage(String address, String key) throws AddressFormatException;

    /**
     * Returns a storage slot at the requested block tag. Tags that resolve to the current head
     * ({@code latest}, {@code pending}, {@code safe}, {@code finalized} or the head height) read
     * the committed state. Historical heights are rejected because XDAGJ keeps a single latest
     * state; they are never silently served from the head.
     */
    default String xdag_getContractStorage(String address, String key, String blockTag)
            throws AddressFormatException {
        return xdag_getContractStorage(address, key);
    }

    /**
     * Returns the contract account record (nonce, code size, existence) and its ledger balance in
     * native units.
     */
    java.util.Map<String, Object> xdag_getContractAccount(String address) throws AddressFormatException;

    /**
     * Returns the contract account at the requested block tag. See
     * {@link #xdag_getContractStorage(String, String, String)} for the tag semantics.
     */
    default java.util.Map<String, Object> xdag_getContractAccount(String address, String blockTag)
            throws AddressFormatException {
        return xdag_getContractAccount(address);
    }

    /**
     * Executes a read-only contract call (equivalent to {@code eth_call}) without touching state.
     */
    java.util.Map<String, Object> xdag_callContract(String from, String to, String data, String gas, String value);

    /**
     * Executes a read-only contract call at the requested block tag. See
     * {@link #xdag_getContractStorage(String, String, String)} for the tag semantics.
     */
    default java.util.Map<String, Object> xdag_callContract(String from, String to, String data,
                                                            String gas, String value, String blockTag) {
        return xdag_callContract(from, to, data, gas, value);
    }

    /**
     * Returns the persisted XRC receipt of a contract transaction.
     */
    java.util.Map<String, Object> xdag_getXrcReceipt(String txHash);

    /**
     * Estimates the gas needed by a contract call.
     */
    String xdag_estimateContractGas(String from, String to, String data, String value);

    /**
     * Deploys a contract using the node wallet default key.
     *
     * <p>The wallet must already be unlocked by the operator (CLI) or by the launcher. The
     * passphrase parameter is ignored and is kept only for binary compatibility: passphrases must
     * never travel over the RPC transport.</p>
     */
    ProcessResponse xdag_personal_deployContract(String initCodeHex, String gas, String gasPrice,
                                                 String value, String passphrase);

    /**
     * Calls a contract using the node wallet default key.
     *
     * <p>The wallet must already be unlocked by the operator. The passphrase parameter is ignored
     * and is kept only for binary compatibility.</p>
     */
    ProcessResponse xdag_personal_callContract(String address, String dataHex, String gas, String gasPrice,
                                               String value, String passphrase);

    /**
     * Returns the current gas market state: base fee, suggested gas price, block gas limit and
     * the gas used by the latest main block.
     */
    java.util.Map<String, Object> xdag_gasPrice();
}
