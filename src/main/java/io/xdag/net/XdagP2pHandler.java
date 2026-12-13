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
package io.xdag.net;

import io.xdag.core.*;
import io.xdag.crypto.core.CryptoProvider;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.commons.lang3.time.FastDateFormat;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;
import org.apache.tuweni.bytes.MutableBytes32;

import com.google.common.util.concurrent.SettableFuture;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.xdag.Kernel;
import io.xdag.config.Config;
import io.xdag.config.spec.NodeSpec;
import io.xdag.consensus.SyncManager;
import io.xdag.net.message.Message;
import io.xdag.net.message.MessageQueue;
import io.xdag.net.message.ReasonCode;
import io.xdag.net.message.consensus.BlockExtRequestMessage;
import io.xdag.net.message.consensus.BlockRequestMessage;
import io.xdag.net.message.consensus.BlocksReplyMessage;
import io.xdag.net.message.consensus.BlocksRequestMessage;
import io.xdag.net.message.consensus.NewBlockMessage;
import io.xdag.net.message.consensus.SumReplyMessage;
import io.xdag.net.message.consensus.SumRequestMessage;
import io.xdag.net.message.consensus.SyncBlockMessage;
import io.xdag.net.message.consensus.SyncBlockRequestMessage;
import io.xdag.net.message.consensus.XdagMessage;
import io.xdag.net.message.p2p.DisconnectMessage;
import io.xdag.net.message.p2p.HelloMessage;
import io.xdag.net.message.p2p.InitMessage;
import io.xdag.net.message.p2p.PingMessage;
import io.xdag.net.message.p2p.PongMessage;
import io.xdag.net.message.p2p.WorldMessage;
import io.xdag.net.node.NodeManager;
import io.xdag.utils.XdagTime;
import io.xdag.utils.exception.UnreachableException;
import lombok.extern.slf4j.Slf4j;

import static io.xdag.config.Constants.*;
import static io.xdag.config.Constants.BI_MAIN_REF;

/**
 * Xdag P2P message handler
 */
@Slf4j
public class XdagP2pHandler extends SimpleChannelInboundHandler<Message> {

    private static final ScheduledExecutorService exec = Executors
            .newSingleThreadScheduledExecutor(new ThreadFactory() {
                private final AtomicInteger cnt = new AtomicInteger(0);

                @Override
                public Thread newThread(Runnable r) {
                    return new Thread(r, "p2p-" + cnt.getAndIncrement());
                }
            });

    private final Channel channel;

    private final Kernel kernel;
    private final Config config;
    private final NodeSpec nodeSpec;
    private final Blockchain chain;
    private final ChannelManager channelMgr;
    private final NodeManager nodeMgr;
    private final PeerClient client;
    private final SyncManager syncMgr;

    private final NetDBManager netdbMgr;
    private final MessageQueue msgQueue;

    private final AtomicBoolean isHandshakeDone = new AtomicBoolean(false);

    private ScheduledFuture<?> getNodes = null;
    private ScheduledFuture<?> pingPong = null;

    private byte[] secret = CryptoProvider.nextBytes(InitMessage.SECRET_LENGTH);
    private long timestamp = System.currentTimeMillis();

    /** Upper bound of blocks served for one BLOCKS_REQUEST. */
    private static final int MAX_BLOCKS_PER_REPLY = 4096;
    /** Maximum number of outstanding block requests remembered per connection. */
    private static final int MAX_PENDING_BLOCK_REQUESTS = 4096;
    /** A NEW_BLOCK that answers our own request is honoured for this long. */
    private static final long BLOCK_REQUEST_TTL_MS = 120_000L;
    /** Identical BLOCK_REQUEST answers are suppressed for this long. */
    private static final long SERVED_BLOCK_TTL_MS = 5_000L;

    /**
     * Hashes this connection asked for. A NEW_BLOCK matching one of them is the answer to our own
     * request and must be processed even while the node is in the sync-old state.
     */
    private final Map<Bytes32, Long> pendingBlockRequests = new ConcurrentHashMap<>();
    /** Recently served block hashes, used to deduplicate repeated BLOCK_REQUEST messages. */
    private final Map<Bytes32, Long> recentlyServedBlocks = new ConcurrentHashMap<>();
    /** Per-connection BLOCK_REQUEST rate limit. */
    private final TokenBucket blockRequestRate = new TokenBucket(256, 128);

    public XdagP2pHandler(Channel channel, Kernel kernel) {
        this.channel = channel;
        this.kernel = kernel;
        this.config = kernel.getConfig();
        this.nodeSpec = kernel.getConfig().getNodeSpec();

        this.chain = kernel.getBlockchain();
        this.channelMgr = kernel.getChannelMgr();
        this.nodeMgr = kernel.getNodeMgr();
        this.client = kernel.getClient();

        this.syncMgr = kernel.getSyncMgr();
        this.netdbMgr = kernel.getNetDBMgr();
        this.msgQueue = channel.getMessageQueue();
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) throws Exception {
        log.debug("P2P handler active, remoteIp = {}, remotePort = {}", channel.getRemoteIp(), channel.getRemotePort());

        // activate message queue
        msgQueue.activate(ctx);

        // disconnect if too many connections
        if (channel.isInbound() && channelMgr.size() >= config.getNodeSpec().getNetMaxInboundConnections()) {
            msgQueue.disconnect(ReasonCode.TOO_MANY_PEERS);
            return;
        }

        if (channel.isInbound()) {
            msgQueue.sendMessage(new InitMessage(secret, timestamp));
        }
        super.channelActive(ctx);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        log.debug("P2P handler inactive, remoteIp = {}", channel.getRemoteIp());

        // deactivate the message queue
        msgQueue.deactivate();

        // stop scheduled workers
        if (getNodes != null) {
            getNodes.cancel(false);
            getNodes = null;
        }

        if (pingPong != null) {
            pingPong.cancel(false);
            pingPong = null;
        }

        super.channelInactive(ctx);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.debug("Exception in P2P handler, remoteIp = {}, remotePort = {}", channel.getRemoteIp(), channel.getRemotePort(),cause);

        // close connection on exception
        ctx.close();
    }

    @Override
    public void channelRead0(final ChannelHandlerContext ctx, Message msg) {
        log.trace("Received message: {}", msg);

        switch (msg.getCode()) {
            /* p2p */
            case DISCONNECT -> onDisconnect(ctx, (DisconnectMessage) msg);
            case PING -> onPing();
            case PONG -> onPong();
            case HANDSHAKE_INIT -> onHandshakeInit((InitMessage) msg);
            case HANDSHAKE_HELLO -> onHandshakeHello((HelloMessage) msg);
            case HANDSHAKE_WORLD -> onHandshakeWorld((WorldMessage) msg);

            /* sync */
            case BLOCKS_REQUEST, BLOCKS_REPLY, SUMS_REQUEST, SUMS_REPLY, BLOCKEXT_REQUEST, BLOCKEXT_REPLY, BLOCK_REQUEST, NEW_BLOCK, SYNC_BLOCK, SYNCBLOCK_REQUEST ->
                    onXdag(msg);
            default -> ctx.fireChannelRead(msg);
        }
    }

    protected void onDisconnect(ChannelHandlerContext ctx, DisconnectMessage msg) {
        ReasonCode reason = msg.getReason();
        log.info("Received a DISCONNECT message: reason = {}, remoteIP = {}",
                reason, channel.getRemoteIp());

        ctx.close();
    }

    protected void onHandshakeInit(InitMessage msg) {
        // unexpected
        if (channel.isInbound()) {
            return;
        }

        // check message
        if (!msg.validate()) {
            this.msgQueue.disconnect(ReasonCode.INVALID_HANDSHAKE);
            return;
        }

        // record the secret
        this.secret = msg.getSecret();
        this.timestamp = msg.getTimestamp();

        // send the HELLO message
        this.msgQueue.sendMessage(new HelloMessage(nodeSpec.getNetwork(), nodeSpec.getNetworkVersion(),
                client.getPeerId(), client.getPort(), config.getClientId(), config.getClientCapabilities().toArray(),
                chain.getLatestMainBlockNumber(), secret, client.getCoinbase(), config.getEnableGenerateBlock(),
                config.getNodeTag()));
    }

    protected void onHandshakeHello(HelloMessage msg) {
        // unexpected
        if (channel.isOutbound()) {
            return;
        }
        Peer peer = msg.getPeer(channel.getRemoteIp());

        // check peer
        ReasonCode code = checkPeer(peer, true);
        if (code != null) {
            msgQueue.disconnect(code);
            return;
        }

        // check message
        if (!Arrays.equals(secret, msg.getSecret()) || !msg.validate(config)) {
            msgQueue.disconnect(ReasonCode.INVALID_HANDSHAKE);
            return;
        }
        // send the WORLD message
        this.msgQueue.sendMessage(new WorldMessage(nodeSpec.getNetwork(), nodeSpec.getNetworkVersion(),
                client.getPeerId(), client.getPort(), config.getClientId(), config.getClientCapabilities().toArray(),
                chain.getLatestMainBlockNumber(), secret, client.getCoinbase(), config.getEnableGenerateBlock(),
                config.getNodeTag()));

        // handshake done
        onHandshakeDone(peer);
    }

    protected void onHandshakeWorld(WorldMessage msg) {
        // unexpected
        if (channel.isInbound()) {
            return;
        }
        Peer peer = msg.getPeer(channel.getRemoteIp());

        // check peer
        ReasonCode code = checkPeer(peer, true);
        if (code != null) {
            msgQueue.disconnect(code);
            return;
        }

        // check message
        if (!Arrays.equals(secret, msg.getSecret()) || !msg.validate(config)) {
            msgQueue.disconnect(ReasonCode.INVALID_HANDSHAKE);
            return;
        }

        // handshake done
        onHandshakeDone(peer);
    }

    private long lastPing;

    protected void onPing() {
        PongMessage pong = new PongMessage();
        msgQueue.sendMessage(pong);
        lastPing = System.currentTimeMillis();
    }

    protected void onPong() {
        if (lastPing > 0) {
            long latency = System.currentTimeMillis() - lastPing;
            channel.getRemotePeer().setLatency(latency);
        }
    }

    protected void onXdag(Message msg) {
        if (!isHandshakeDone.get()) {
            return;
        }

        switch (msg.getCode()) {
            case NEW_BLOCK -> processNewBlock((NewBlockMessage) msg);
            case BLOCK_REQUEST -> processBlockRequest((BlockRequestMessage) msg);
            case BLOCKS_REQUEST -> processBlocksRequest((BlocksRequestMessage) msg);
            case BLOCKS_REPLY -> processBlocksReply((BlocksReplyMessage) msg);
            case SUMS_REQUEST -> processSumsRequest((SumRequestMessage) msg);
            case SUMS_REPLY -> processSumsReply((SumReplyMessage) msg);
            case BLOCKEXT_REQUEST -> processBlockExtRequest((BlockExtRequestMessage) msg);
            case SYNC_BLOCK -> processSyncBlock((SyncBlockMessage) msg);
            case SYNCBLOCK_REQUEST -> processSyncBlockRequest((SyncBlockRequestMessage) msg);
            default -> throw new UnreachableException();
        }
    }

    /**
     * Check whether the peer is valid to connect.
     */
    private ReasonCode checkPeer(Peer peer, boolean newHandShake) {
        // has to be same network
        if (newHandShake && !nodeSpec.getNetwork().equals(peer.getNetwork())) {
            return ReasonCode.BAD_NETWORK;
        }

        // has to be compatible version
        if (nodeSpec.getNetworkVersion() != peer.getNetworkVersion()) {
            return ReasonCode.BAD_NETWORK_VERSION;
        }

        // XRC is a hard fork: the peer must execute contracts and agree on the fork identity.
        if (config.getClientCapabilities().isSupported(Capability.SMART_CONTRACT)) {
            if (peer.getCapabilities() == null
                    || !Arrays.asList(peer.getCapabilities()).contains(Capability.SMART_CONTRACT.name())) {
                log.debug("Rejecting peer {}: it does not advertise the SMART_CONTRACT capability",
                        peer.getIp());
                return ReasonCode.BAD_NETWORK_VERSION;
            }
            if (!ForkIdentity.matches(peer.getClientId(), config.getXrcSpec().getXrcChainId(),
                    config.getXrcSpec().getXrcActivationHeight())) {
                log.debug("Rejecting peer {}: fork identity {} does not match chainId={} height={}",
                        peer.getIp(), peer.getClientId(), config.getXrcSpec().getXrcChainId(),
                        config.getXrcSpec().getXrcActivationHeight());
                return ReasonCode.BAD_NETWORK;
            }
        }

        return null;
    }

    private void onHandshakeDone(Peer peer) {
        if (isHandshakeDone.compareAndSet(false, true)) {
            // register into channel manager
            channelMgr.onChannelActive(channel, peer);

            // start ping pong
            pingPong = exec.scheduleAtFixedRate(() -> msgQueue.sendMessage(new PingMessage()),
                    channel.isInbound() ? 1 : 0, 1, TimeUnit.MINUTES);
        } else {
            msgQueue.disconnect(ReasonCode.HANDSHAKE_EXISTS);
        }
    }

    /**
     * ********************** Message Processing * ***********************
     */
    protected void processNewBlock(NewBlockMessage msg) {
        Block block = msg.getBlock();
        boolean answeredRequest = takePendingBlockRequest(block.getHashLow());
        if (syncMgr.isSyncOld() && !answeredRequest) {
            // Gossip is not useful while a sync-old window is being downloaded, but the answer to
            // our own BLOCK_REQUEST must not be dropped: it would stall the missing-parent chain.
            return;
        }

        log.debug("processNewBlock:{} from node {}{}", block.getHashLow(), channel.getRemoteAddress(),
                answeredRequest ? " (answer to our request)" : "");
        BlockWrapper bw = new BlockWrapper(block, msg.getTtl() - 1, channel.getRemotePeer(), false);
        syncMgr.validateAndAddNewBlock(bw);
    }

    protected void processSyncBlock(SyncBlockMessage msg) {
        Block block = msg.getBlock();
        chain.putSyncTxStatus(block.getHashLow(), msg.getExecutionState());
        log.debug("processSyncBlock:{}  from node {}", block.getHashLow(), channel.getRemoteAddress());
        BlockWrapper bw = new BlockWrapper(block, msg.getTtl() - 1, channel.getRemotePeer(), true);
        syncMgr.validateAndAddNewBlock(bw);
    }

    /**
     * A block request responds to a block and starts a thread to continuously send blocks over a period of time. *
     */
    protected void processBlocksRequest(BlocksRequestMessage msg) {
        // Update the status of the entire network
        updateXdagStats(msg);
        long startTime = msg.getStarttime();
        long endTime = msg.getEndtime();
        long random = msg.getRandom();

        if (startTime <= 0 || endTime <= startTime
                || endTime - startTime > io.xdag.config.Constants.REQUEST_BLOCKS_MAX_TIME) {
            log.debug("Rejecting oversized block range {}..{} from {} (max span {})",
                    startTime, endTime, channel.getRemoteAddress(),
                    io.xdag.config.Constants.REQUEST_BLOCKS_MAX_TIME);
            msgQueue.sendMessage(new BlocksReplyMessage(startTime, endTime, random, chain.getXdagStats()));
            return;
        }
        log.debug("Send blocks between {} and {} to node {}",
                FastDateFormat.getInstance("yyyy-MM-dd HH:mm:ss.SSS").format(XdagTime.xdagTimestampToMs(startTime)),
                FastDateFormat.getInstance("yyyy-MM-dd HH:mm:ss.SSS").format(XdagTime.xdagTimestampToMs(endTime)),
                channel.getRemoteAddress());
        List<Block> blocks = new java.util.ArrayList<>(chain.getBlocksByTime(startTime, endTime));
        // Payload blocks that are still buffered in memory are not part of the block store yet,
        // but a syncing peer needs them to validate the transactions they carry.
        for (Block poolBlock : chain.getPoolBlocksByTime(startTime, endTime)) {
            if (blocks.size() >= MAX_BLOCKS_PER_REPLY) {
                break;
            }
            blocks.add(poolBlock);
        }
        if (blocks.size() > MAX_BLOCKS_PER_REPLY) {
            blocks = blocks.subList(0, MAX_BLOCKS_PER_REPLY);
        }
        for (Block block : blocks) {
            byte executionState = 0;
            if (chain.isTxBlock(block)) {
                int flag = block.getInfo().getFlags() & ~(BI_OURS | BI_REMARK);
                // 1C
                if (flag == (BI_REF | BI_MAIN_REF | BI_APPLIED)) {
                    executionState = 1;
                } else if (flag == (BI_REF | BI_MAIN_REF)) {// 18
                    executionState = 2;
                }
            }
            SyncBlockMessage blockMsg = new SyncBlockMessage(block, 1, executionState);
            msgQueue.sendMessage(blockMsg);
        }
        msgQueue.sendMessage(new BlocksReplyMessage(startTime, endTime, random, chain.getXdagStats()));
    }

    protected void processBlocksReply(BlocksReplyMessage msg) {
        updateXdagStats(msg);
        long randomSeq = msg.getRandom();
        SettableFuture<Bytes> sf = kernel.getSync().getBlocksRequestMap().get(randomSeq);
        if (sf != null) {
            sf.set(Bytes.wrap(new byte[]{0}));
        }
    }

    /**
     * Fill the last 8 fields of the sumRequest with your own sum, change the type to reply, and send.
     */
    protected void processSumsRequest(SumRequestMessage msg) {
        updateXdagStats(msg);
        MutableBytes sums = MutableBytes.create(256);
        // TODO: paulochen Handling SUM requests
        kernel.getBlockStore().loadSum(msg.getStarttime(),msg.getEndtime(),sums);
        SumReplyMessage reply = new SumReplyMessage(msg.getEndtime(), msg.getRandom(),
                chain.getXdagStats(), sums);
        msgQueue.sendMessage(reply);
    }

    protected void processSumsReply(SumReplyMessage msg) {
        updateXdagStats(msg);
        long randomSeq = msg.getRandom();
        SettableFuture<Bytes> sf = kernel.getSync().getSumsRequestMap().get(randomSeq);
        if (sf != null) {
            sf.set(msg.getSum());
        }
    }

    protected void processBlockExtRequest(BlockExtRequestMessage msg) {
    }

    protected void processBlockRequest(BlockRequestMessage msg) {
        if (!blockRequestRate.tryAcquire()) {
            log.debug("Rate-limiting BLOCK_REQUEST from {}", channel.getRemoteAddress());
            return;
        }
        Bytes32 hashLow = Bytes32.wrap(msg.getHash());
        long now = System.currentTimeMillis();
        Long served = recentlyServedBlocks.get(hashLow);
        if (served != null && now - served < SERVED_BLOCK_TTL_MS) {
            // The peer asked for the same block twice within the deduplication window.
            return;
        }
        if (recentlyServedBlocks.size() >= MAX_PENDING_BLOCK_REQUESTS) {
            recentlyServedBlocks.entrySet().removeIf(
                    entry -> now - entry.getValue() >= SERVED_BLOCK_TTL_MS);
        }
        recentlyServedBlocks.put(hashLow, now);

        Block block = chain.getBlockByHash(hashLow, true);
        int ttl = config.getNodeSpec().getTTL();
        if (block != null) {
            log.debug("processBlockRequest: findBlock{}", hashLow.toHexString());
            NewBlockMessage message = new NewBlockMessage(block, ttl);
            msgQueue.sendMessage(message);
        }
    }

    private void processSyncBlockRequest(SyncBlockRequestMessage msg) {
        Bytes hash = msg.getHash();
        Block block = chain.getBlockByHash(Bytes32.wrap(hash), true);
        if (block != null) {
            log.debug("processSyncBlockRequest, findBlock: {}, to node: {}", Bytes32.wrap(hash).toHexString(), channel.getRemoteAddress());
            byte executionState = 0;
            if (chain.isTxBlock(block)) {
                int flag = block.getInfo().getFlags() & ~(BI_OURS | BI_REMARK);
                // 1C,applied
                if (flag == (BI_REF | BI_MAIN_REF | BI_APPLIED)) {
                    executionState = 1;
                } else if (flag == (BI_REF | BI_MAIN_REF)) {// 18 rejected
                    executionState = 2;
                }
            }
            SyncBlockMessage message = new SyncBlockMessage(block, 1, executionState);
            msgQueue.sendMessage(message);
        }
    }

    /**
     * ********************** Xdag Message ************************
     */
    public void sendNewBlock(Block newBlock, int TTL) {
        log.debug("send block:{} to node:{}", newBlock.getHashLow(), channel.getRemoteAddress());
        NewBlockMessage msg = new NewBlockMessage(newBlock, TTL);
        sendMessage(msg);
    }

    public long sendGetBlocks(long startTime, long endTime) {
        log.debug("Request blocks between {} and {} from node {}",
                FastDateFormat.getInstance("yyyy-MM-dd HH:mm:ss.SSS").format(XdagTime.xdagTimestampToMs(startTime)),
                FastDateFormat.getInstance("yyyy-MM-dd HH:mm:ss.SSS").format(XdagTime.xdagTimestampToMs(endTime)),
                channel.getRemoteAddress());
        BlocksRequestMessage msg = new BlocksRequestMessage(startTime, endTime, chain.getXdagStats());
        sendMessage(msg);
        return msg.getRandom();
    }

    public long sendGetBlock(MutableBytes32 hash, boolean isOld) {
        rememberBlockRequest(Bytes32.wrap(hash));
        XdagMessage msg;
        //        log.debug("sendGetBlock:[{}]", Hex.toHexString(hash));
        msg = isOld ? new SyncBlockRequestMessage(hash, kernel.getBlockchain().getXdagStats())
                : new BlockRequestMessage(hash, kernel.getBlockchain().getXdagStats());
        log.debug("Request block {} isold: {} from node {}", hash, isOld,channel.getRemoteAddress());
        sendMessage(msg);
        return msg.getRandom();
    }

    public long sendGetSums(long startTime, long endTime) {
        SumRequestMessage msg = new SumRequestMessage(startTime, endTime, chain.getXdagStats());
        sendMessage(msg);
        log.debug("Request blocks time from startTime:{} ,endEime:{}" , startTime, endTime);
        return msg.getRandom();
    }

    /** Records that this connection is waiting for {@code hashLow}. */
    private void rememberBlockRequest(Bytes32 hashLow) {
        long now = System.currentTimeMillis();
        if (pendingBlockRequests.size() >= MAX_PENDING_BLOCK_REQUESTS) {
            pendingBlockRequests.entrySet().removeIf(
                    entry -> now - entry.getValue() >= BLOCK_REQUEST_TTL_MS);
        }
        pendingBlockRequests.put(hashLow, now);
    }

    /** Returns whether {@code hashLow} is a still-relevant answer to one of our requests. */
    private boolean takePendingBlockRequest(Bytes32 hashLow) {
        Long requestedAt = pendingBlockRequests.remove(hashLow);
        return requestedAt != null && System.currentTimeMillis() - requestedAt <= BLOCK_REQUEST_TTL_MS;
    }

    public void sendMessage(Message message) {
        msgQueue.sendMessage(message);
    }

    /** Simple per-connection token bucket used to rate-limit block requests. */
    private static final class TokenBucket {
        private final int capacity;
        private final double refillPerNano;
        private double tokens;
        private long lastRefill;

        private TokenBucket(int capacity, int refillPerSecond) {
            this.capacity = capacity;
            this.tokens = capacity;
            this.refillPerNano = refillPerSecond / 1_000_000_000.0;
            this.lastRefill = System.nanoTime();
        }

        private synchronized boolean tryAcquire() {
            long now = System.nanoTime();
            tokens = Math.min(capacity, tokens + (now - lastRefill) * refillPerNano);
            lastRefill = now;
            if (tokens < 1.0) {
                return false;
            }
            tokens -= 1.0;
            return true;
        }
    }

    public void updateXdagStats(XdagMessage message) {
        // Confirm that the remote stats has been updated, used to check local state.
        syncMgr.getIsUpdateXdagStats().compareAndSet(false, true);
        XdagStats remoteXdagStats = message.getXdagStats();
        chain.getXdagStats().update(remoteXdagStats);
    }

}
