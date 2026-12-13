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

import io.xdag.evm.DataWord;
import io.xdag.evm.client.Repository;
import org.apache.tuweni.bytes.Bytes;

import java.math.BigInteger;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * A journaled overlay over the contract state and the XDAG ledger.
 *
 * <p>The class implements the EVM {@link Repository} contract. Every nested EVM call frame gets
 * a child repository ({@link #startTracking()}); a successful frame merges its changes into its
 * parent, a reverted frame simply drops them. The engine only persists the root repository after
 * the whole transaction succeeded, which makes EVM state changes atomic from the chain's point of
 * view.</p>
 *
 * <p>Balances are never stored in this class: reads go through {@link XrcLedger} and
 * {@link #addBalance} records a delta which the engine applies (together with an undo record) in
 * one journaled step.</p>
 */
public class XrcRepository implements Repository {

    private final XrcRepository parent;
    private final XrcContractStore store;
    private final XrcLedger ledger;
    private final Bytes txSender;
    private final long txNonce;

    /** addr20 -> account, {@code null} value marks an explicit delete. */
    private final Map<Bytes, XrcAccount> accounts = new HashMap<>();
    /** storageKey(addr,key) -> value, {@code null} value marks an explicit delete. */
    private final Map<Bytes, DataWord> storage = new HashMap<>();
    /** addr20 -> balance delta in native units. */
    private final Map<Bytes, BigInteger> balanceDeltas = new HashMap<>();
    /** accounts that must be removed including all their storage rows. */
    private final Set<Bytes> deletedAccounts = new HashSet<>();

    public XrcRepository(XrcContractStore store, XrcLedger ledger, Bytes txSender, long txNonce) {
        this.parent = null;
        this.store = store;
        this.ledger = ledger;
        this.txSender = txSender;
        this.txNonce = txNonce;
    }

    private XrcRepository(XrcRepository parent) {
        this.parent = parent;
        this.store = parent.store;
        this.ledger = parent.ledger;
        this.txSender = parent.txSender;
        this.txNonce = parent.txNonce;
    }

    // ------------------------------------------------------------------
    // state reads
    // ------------------------------------------------------------------

    private XrcAccount readAccount(Bytes address) {
        if (accounts.containsKey(address)) {
            return accounts.get(address);
        }
        if (parent != null) {
            return parent.readAccount(address);
        }
        return store.getAccount(address);
    }

    private DataWord readStorage(Bytes storageKey) {
        if (storage.containsKey(storageKey)) {
            return storage.get(storageKey);
        }
        if (parent != null) {
            return parent.readStorage(storageKey);
        }
        byte[] raw = store.get(storageKey.toArray());
        return raw == null ? null : DataWord.of(Bytes.wrap(raw));
    }

    private XrcAccount accountForWrite(Bytes address) {
        XrcAccount current = readAccount(address);
        return current == null ? new XrcAccount() : current.copy();
    }

    /**
     * CREATE conflict detection follows Ethereum: an account exists for this purpose only when it
     * has code or a non-zero nonce. A balance alone (for example a dust pre-funding of a future
     * contract address) must not prevent deployment.
     */
    @Override
    public boolean exists(Bytes address) {
        XrcAccount account = readAccount(address);
        if (account == null) {
            return false;
        }
        return account.hasCode() || account.getNonce() > 0;
    }

    @Override
    public void createAccount(Bytes address) {
        if (readAccount(address) == null) {
            accounts.put(address, new XrcAccount());
            deletedAccounts.remove(address);
        }
    }

    @Override
    public void delete(Bytes address) {
        accounts.put(address, null);
        deletedAccounts.add(address);
        Bytes prefix = Bytes.wrap(XrcContractStore.storagePrefix(address));
        storage.keySet().removeIf(key -> key.size() >= prefix.size() && key.slice(0, prefix.size()).equals(prefix));
    }

    @Override
    public long increaseNonce(Bytes address) {
        // XDAG already advanced the transaction nonce before the block was applied; do not count
        // the outer transaction twice. Internal CREATE frames use contract accounts and behave
        // like Ethereum.
        if (address.equals(txSender)) {
            return txNonce;
        }
        XrcAccount account = accountForWrite(address);
        long nonce = account.getNonce() + 1;
        account.setNonce(nonce);
        accounts.put(address, account);
        deletedAccounts.remove(address);
        return nonce;
    }

    @Override
    public long setNonce(Bytes address, long nonce) {
        XrcAccount account = accountForWrite(address);
        account.setNonce(nonce);
        accounts.put(address, account);
        deletedAccounts.remove(address);
        return nonce;
    }

    @Override
    public long getNonce(Bytes address) {
        if (address.equals(txSender)) {
            return txNonce;
        }
        XrcAccount account = readAccount(address);
        return account == null ? 0 : account.getNonce();
    }

    @Override
    public void saveCode(Bytes address, Bytes code) {
        XrcAccount account = accountForWrite(address);
        account.setCode(code.toArray());
        accounts.put(address, account);
        deletedAccounts.remove(address);
    }

    @Override
    public Bytes getCode(Bytes address) {
        XrcAccount account = readAccount(address);
        return account == null ? Bytes.EMPTY : account.getCodeBytes();
    }

    @Override
    public void putStorageRow(Bytes address, DataWord key, DataWord value) {
        Bytes storageKey = Bytes.wrap(XrcContractStore.storageKey(address, key.getData()));
        storage.put(storageKey, value == null || value.isZero() ? null : value);
    }

    @Override
    public DataWord getStorageRow(Bytes address, DataWord key) {
        return readStorage(Bytes.wrap(XrcContractStore.storageKey(address, key.getData())));
    }

    @Override
    public BigInteger getBalance(Bytes address) {
        BigInteger balance = ledger.getBalance(address);
        if (parent != null) {
            balance = balance.add(parent.accumulatedDelta(address));
        }
        return balance.add(balanceDeltas.getOrDefault(address, BigInteger.ZERO));
    }

    @Override
    public BigInteger addBalance(Bytes address, BigInteger value) {
        BigInteger current = balanceDeltas.getOrDefault(address, BigInteger.ZERO).add(value);
        BigInteger resulting = getBalanceWithoutSelf(address).add(current);
        if (resulting.signum() < 0) {
            throw new IllegalArgumentException("insufficient balance for " + address.toHexString());
        }
        if (resulting.compareTo(XrcLedger.MAX_BALANCE) > 0) {
            throw new IllegalArgumentException("balance overflow for " + address.toHexString());
        }
        balanceDeltas.put(address, current);
        return resulting;
    }

    private BigInteger getBalanceWithoutSelf(Bytes address) {
        BigInteger balance = ledger.getBalance(address);
        if (parent != null) {
            balance = balance.add(parent.accumulatedDelta(address));
        }
        return balance;
    }

    private BigInteger accumulatedDelta(Bytes address) {
        BigInteger total = balanceDeltas.getOrDefault(address, BigInteger.ZERO);
        if (parent != null) {
            total = total.add(parent.accumulatedDelta(address));
        }
        return total;
    }

    // ------------------------------------------------------------------
    // frame management
    // ------------------------------------------------------------------

    @Override
    public Repository startTracking() {
        return new XrcRepository(this);
    }

    @Override
    public Repository clone() {
        // Snapshot of the state before this frame started (used as the "original" repository for
        // SSTORE gas metering). A root repository has no uncommitted changes at transaction start.
        XrcRepository snapshot = new XrcRepository(store, ledger, txSender, txNonce);
        if (parent != null) {
            snapshot.accounts.putAll(parent.accounts);
            snapshot.storage.putAll(parent.storage);
            snapshot.balanceDeltas.putAll(parent.balanceDeltas);
            snapshot.deletedAccounts.addAll(parent.deletedAccounts);
        }
        return snapshot;
    }

    @Override
    public void commit() {
        if (parent == null) {
            return;
        }
        accounts.forEach((address, account) -> {
            if (account == null) {
                parent.accounts.put(address, null);
                parent.deletedAccounts.add(address);
            } else {
                parent.accounts.put(address, account);
                parent.deletedAccounts.remove(address);
            }
        });
        storage.forEach(parent.storage::put);
        balanceDeltas.forEach((address, delta) -> parent.balanceDeltas.merge(address, delta, BigInteger::add));
        parent.deletedAccounts.addAll(deletedAccounts);
        clear();
    }

    @Override
    public void rollback() {
        clear();
    }

    private void clear() {
        accounts.clear();
        storage.clear();
        balanceDeltas.clear();
        deletedAccounts.clear();
    }

    // ------------------------------------------------------------------
    // accessors used by the engine when persisting a successful transaction
    // ------------------------------------------------------------------

    public Map<Bytes, XrcAccount> getAccounts() {
        return accounts;
    }

    public Map<Bytes, DataWord> getStorage() {
        return storage;
    }

    public Map<Bytes, BigInteger> getBalanceDeltas() {
        return balanceDeltas;
    }

    public Set<Bytes> getDeletedAccounts() {
        return deletedAccounts;
    }

    public Bytes getTxSender() {
        return txSender;
    }
}
