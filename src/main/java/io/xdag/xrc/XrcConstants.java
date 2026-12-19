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

/**
 * Protocol constants of the XRC ("XDAG Request Contract") smart contract layer.
 *
 * <p>XRC reuses the existing 512-byte XDAG block format. A contract transaction is a regular
 * account-model transaction block whose {@code REMARK} field carries a 32-byte commitment and
 * which additionally references up to {@link #MAX_PAYLOAD_CHUNKS} zero-value "payload blocks".
 * Each payload block carries {@link #CHUNK_BYTES} bytes of the serialized, signed-by-the-block
 * transaction envelope. This keeps the on-wire block format untouched: nodes that do not know
 * about XRC simply see a transfer plus a few extra zero-value references.</p>
 */
public final class XrcConstants {

    private XrcConstants() {
    }

    /** Envelope version understood by this implementation. */
    public static final byte VERSION = 1;

    /** Magic prefix of an XRC transaction remark ("XRC1"). */
    public static final byte[] REMARK_MAGIC = new byte[] {'X', 'R', 'C', '1'};

    /** Magic prefix of an XRC payload block ("XDAGXRC1", 8 bytes, stored in the transport word). */
    public static final byte[] DATA_BLOCK_MAGIC = new byte[] {'X', 'D', 'A', 'G', 'X', 'R', 'C', '1'};

    /**
     * Number of payload bytes carried by one payload block. 13 of the 15 free fields carry data;
     * field 14 optionally references the next payload block of the chain and field 15 is unused.
     */
    public static final int CHUNK_BYTES = 13 * 32;

    /**
     * Maximum number of payload blocks in one chain. The transaction block references only the
     * head of the chain, so this is a protocol policy bound (payload size), not a block field
     * limit. 64 chunks allow a 26 KB envelope, enough for typical Solidity deployments.
     */
    public static final int MAX_PAYLOAD_CHUNKS = 64;

    /** Maximum serialized envelope size. */
    public static final int MAX_ENVELOPE_BYTES = MAX_PAYLOAD_CHUNKS * CHUNK_BYTES;

    /** Fixed size of the envelope header, followed by {@code data}. */
    public static final int ENVELOPE_HEADER_BYTES = 80;

    /** Default upper bound for a single transaction gas limit. */
    public static final long DEFAULT_MAX_GAS_LIMIT = 10_000_000L;

    /**
     * Maximum number of payload chunks (512-byte blocks) a main block may carry. Bounds the DAG
     * storage and propagation cost of one block independently of the per-transaction limit.
     */
    public static final int MAX_PAYLOAD_CHUNKS_PER_BLOCK = 256;

    /** Maximum number of payload chunks one sender may place in a single main block. */
    public static final int MAX_PAYLOAD_CHUNKS_PER_ADDRESS = 128;

    // ------------------------------------------------------------------
    // Gas market (protocol constants, not configurable)
    // ------------------------------------------------------------------

    /** Aggregate gas limit of all contract transactions applied by one main block. */
    public static final long BLOCK_GAS_LIMIT = 30_000_000L;

    /** Gas usage at which the base fee stays unchanged (half of the block limit). */
    public static final long BLOCK_GAS_TARGET = BLOCK_GAS_LIMIT / 2;

    /**
     * Base fee is expressed in native XDAG ledger units per gas. The initial value targets
     * roughly 0.001 XDAG for a 21,000 gas transfer (1 XDAG = 2^32 native units).
     */
    public static final long INITIAL_BASE_FEE = 200L;

    /** The base fee decays when blocks stay below the target but never falls below this floor. */
    public static final long MIN_BASE_FEE = 100L;

    /** Upper bound of the base fee to keep fee arithmetic inside a signed 64 bit value. */
    public static final long MAX_BASE_FEE = 10_000_000L;

    /**
     * The base-fee part of every gas payment is burned (EIP-1559 style); only the part of the bid
     * above the base fee is paid to the miner. This makes base-fee manipulation cost real value.
     */
    public static final boolean BURN_BASE_FEE = true;

    /** Maximum change of the base fee per block: 1/8 (12.5%). */
    public static final long BASE_FEE_CHANGE_DENOMINATOR = 8L;

    /** Maximum gas price a user may bid, in native units per gas. */
    public static final long MAX_GAS_PRICE = 1_000_000_000L;

    /**
     * Storage deposit per net new byte of contract storage or code, in native ledger units. The
     * deposit is held by the protocol and refunded when the same state is freed again, so
     * permanent state growth is paid for instead of being subsidised by all nodes.
     */
    public static final long STORAGE_DEPOSIT_PER_BYTE = 100_000L;

    /** Gas-market records older than this are pruned when archive mode is off. */
    public static final long GAS_RECORD_RETENTION_BLOCKS = 1024L;

    /** State digests older than this are pruned when archive mode is off. */
    public static final long GAS_DIGEST_RETENTION_BLOCKS = 1024L;

    /** Gas charged per payload block to account for DAG storage and propagation. */
    /**
     * Payload bytes are charged at the same rate as non-zero calldata. A payload block carries
     * 416 bytes, so the per-block surcharge is {@code 416 * 68 = 28,288} gas.
     */
    public static final long PAYLOAD_GAS_PER_BYTE = 68L;
    public static final long PAYLOAD_BLOCK_GAS = 416L * PAYLOAD_GAS_PER_BYTE;

    /**
     * Gas cap for unauthenticated read-only RPC calls. The call does not pay a fee, so it must not
     * be able to consume a full block's compute budget per request.
     */
    public static final long READ_ONLY_GAS_CAP = 1_000_000L;

    /** Size of the envelope commitment stored in the remark. */
    public static final int REMARK_HASH_BYTES = 24;

    /** XRC operation codes stored in the remark. */
    public static final byte OP_CREATE = 1;
    public static final byte OP_CALL = 2;

    // Contract state key prefixes (RocksDB "CONTRACT" database).
    public static final byte STATE_ACCOUNT = 0x01;
    public static final byte STATE_STORAGE = 0x02;
    public static final byte STATE_RECEIPT = 0x03;
    public static final byte STATE_JOURNAL = 0x04;
    public static final byte STATE_META = 0x05;
    public static final byte STATE_JOURNAL_INDEX = 0x06;
    public static final byte STATE_RECEIPT_INDEX = 0x07;
    /** Promoted payload chains that are not yet applied by a main block. */
    public static final byte STATE_PAYLOAD_REF = 0x08;

    /**
     * Reorg window for undo journals. A deeper reorg cannot restore contract state from the
     * journal and must be handled by a resync; receipts are retained for RPC history separately.
     */
    public static final long JOURNAL_RETENTION_BLOCKS = 256L;
    /** Receipts are kept for roughly six days of main blocks and then pruned. */
    public static final long RECEIPT_RETENTION_BLOCKS = 8192L;
    /**
     * A promoted payload chain that no main block applied within this many blocks is considered
     * abandoned. Its blocks are deleted when the transaction block itself is gone as well.
     */
    public static final long PAYLOAD_PENDING_RETENTION_BLOCKS = 512L;
}
