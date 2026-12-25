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

/**
 * Fork identity advertised in the handshake client id.
 *
 * <p>Peers must agree on the XRC replay-protection chain id and on the activation height. Both
 * values are appended to the client id (which is part of the signed handshake) as
 * {@code +xrc.<chainId>.<activationHeight>}. The protocol version is bumped as well, so an
 * upgraded node refuses to sync with a node from the pre-XRC fork instead of silently accepting
 * blocks it cannot validate.</p>
 */
public final class ForkIdentity {

    private static final String MARKER = "+xrc.";

    private ForkIdentity() {
    }

    /** Appends the fork identity to a client id. */
    public static String encode(String clientId, int chainId, long activationHeight) {
        return clientId + MARKER + chainId + "." + activationHeight;
    }

    /**
     * Parses the chain id and activation height from a client id.
     *
     * @return a two-element array {@code {chainId, activationHeight}}, or {@code null} when the
     *         peer does not advertise a fork identity
     */
    public static long[] decode(String clientId) {
        if (clientId == null) {
            return null;
        }
        int marker = clientId.lastIndexOf(MARKER);
        if (marker < 0) {
            return null;
        }
        String[] parts = clientId.substring(marker + MARKER.length()).split("\\.");
        if (parts.length != 2) {
            return null;
        }
        try {
            return new long[] {Long.parseLong(parts[0]), Long.parseLong(parts[1])};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Whether the peer advertises exactly the local chain id and activation height. */
    public static boolean matches(String peerClientId, int chainId, long activationHeight) {
        long[] identity = decode(peerClientId);
        return identity != null && identity[0] == chainId && identity[1] == activationHeight;
    }
}
