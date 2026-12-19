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

package io.xdag.cli;

import io.xdag.Kernel;
import io.xdag.core.AbstractXdagLifecycle;
import java.lang.reflect.Field;
import java.util.logging.Level;
import lombok.extern.slf4j.Slf4j;
import org.jline.builtins.telnet.ConnectionManager;
import org.jline.builtins.telnet.PortListener;
import org.jline.builtins.telnet.Telnet;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;

/**
 * Telnet server implementation for remote CLI access
 */
@Slf4j
public class TelnetServer extends AbstractXdagLifecycle {

    private final Kernel kernel;
    private final String ip;
    private final int port;
    private Terminal terminal;
    private Shell xShell;
    private Telnet telnetServer;

    /**
     * Constructor for TelnetServer
     * @param kernel Kernel instance for XDAG operations
     */
    public TelnetServer(final Kernel kernel) {
        this.ip = kernel.getConfig().getAdminSpec().getAdminTelnetIp();
        this.port = kernel.getConfig().getAdminSpec().getAdminTelnetPort();
        this.kernel = kernel;
    }

    /**
     * Starts the telnet server
     * Creates a terminal, initializes the shell and starts listening for connections
     */
    @Override
    protected void doStart() {
        String password = kernel.getConfig().getAdminSpec().getAdminTelnetPassword();
        if (password == null || password.isEmpty()) {
            log.warn("Admin telnet server is disabled: admin.telnet.password is not configured");
            return;
        }
        try {
            terminal = TerminalBuilder.builder().build();
            xShell = new Shell();
            xShell.setKernel(kernel);
            telnetServer = new Telnet(terminal, xShell);
            // JLine's telnetd argument parser expects argv[0] to be the command name.
            telnetServer.telnetd(new String[]{"telnetd", "-i" + ip, "-p" + port, "start"});
        } catch (Exception e) {
            log.error(e.getMessage(), e);
        }
    }

    @Override
    protected void doStop() {
        if (telnetServer != null) {
            java.util.logging.Logger connectionLog =
                    java.util.logging.Logger.getLogger(ConnectionManager.class.getName());
            java.util.logging.Logger portLog =
                    java.util.logging.Logger.getLogger(PortListener.class.getName());
            java.util.logging.Logger ioLog =
                    java.util.logging.Logger.getLogger("org.jline.builtins.telnet.TelnetIO");
            Level connectionLevel = connectionLog.getLevel();
            Level portLevel = portLog.getLevel();
            Level ioLevel = ioLog.getLevel();
            try {
                // Waking the housekeeper makes its sleep throw and stop() interrupt the listener
                // join. Those expected shutdown interrupts are not useful error reports.
                connectionLog.setLevel(Level.OFF);
                portLog.setLevel(Level.OFF);
                ioLog.setLevel(Level.OFF);
                // JLine's telnetd argument parser expects argv[0] to be the command name.
                wakeTelnetHousekeepingThread();
                telnetServer.telnetd(new String[]{"telnetd", "stop"});
            } catch (Exception e) {
                log.error(e.getMessage(), e);
            } finally {
                connectionLog.setLevel(connectionLevel);
                portLog.setLevel(portLevel);
                ioLog.setLevel(ioLevel);
            }
            if (terminal != null) {
                try {
                    terminal.close();
                } catch (Exception e) {
                    log.error(e.getMessage(), e);
                }
            }
            telnetServer = null;
            terminal = null;
        }
    }

    /**
     * JLine's telnet ConnectionManager joins its housekeeping thread while stopping, and that
     * thread sleeps for 60 seconds between checks. When {@code terminate} is entered through a
     * telnet connection, stopping synchronously would therefore block the command for up to a
     * minute. Wake the housekeeper so the join returns immediately; the JLine version is pinned in
     * the build, and a reflective failure still falls back to the normal stop path.
     */
    private void wakeTelnetHousekeepingThread() {
        try {
            Field managerField = Telnet.class.getDeclaredField("connectionManager");
            managerField.setAccessible(true);
            Object manager = managerField.get(telnetServer);
            if (manager == null) {
                return;
            }
            Field threadField = ConnectionManager.class.getDeclaredField("thread");
            threadField.setAccessible(true);
            Object housekeeper = threadField.get(manager);
            if (housekeeper instanceof Thread thread) {
                thread.interrupt();
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.debug("Could not wake the JLine telnet housekeeping thread", e);
        }
    }

}
