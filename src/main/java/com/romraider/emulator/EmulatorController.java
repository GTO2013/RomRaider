/*
 * RomRaider Open-Source Tuning, Logging and Reflashing
 * Copyright (C) 2006-2025 RomRaider.com
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, write to the Free Software Foundation, Inc.,
 * 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
 */

package com.romraider.emulator;

import static javax.swing.JOptionPane.ERROR_MESSAGE;
import static javax.swing.JOptionPane.INFORMATION_MESSAGE;
import static javax.swing.JOptionPane.OK_CANCEL_OPTION;
import static javax.swing.JOptionPane.OK_OPTION;
import static javax.swing.JOptionPane.WARNING_MESSAGE;

import java.awt.Color;
import java.awt.Component;
import java.awt.GridLayout;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.IOException;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.ResourceBundle;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import com.romraider.editor.ecu.ECUEditor;
import com.romraider.editor.ecu.ECUEditorManager;
import com.romraider.maps.Rom;
import com.romraider.util.ResourceUtil;

/**
 * The editor's ROM emulator: connects one, links it to an open image and
 * keeps the menu's settings.  Used on the Swing thread; device I/O runs on
 * worker threads.
 *
 * A connected emulator is always linked to one open image: connecting ends
 * with the two holding the same bytes, one way or the other, or with no
 * connection.  The status bar shows how they stand (see Link).
 */
public final class EmulatorController {
    private static final ResourceBundle rb = new ResourceUtil().getBundle(EmulatorController.class.getName());
    private static final EmulatorController INSTANCE = new EmulatorController();

    private static final Color IN_SYNC_COLOR = new Color(0xC8, 0xE6, 0xC9);
    private static final Color PENDING_COLOR = new Color(0xFF, 0xD5, 0x4F);

    // How the emulator and the editor's image stand to each other
    public enum Link {
        // No emulator, or one at work: connecting, reading, uploading
        DISCONNECTED,
        // The emulator holds the image as it is in the editor
        IN_SYNC,
        // Linked, with edits the emulator doesn't have yet (Live Updates are off)
        PENDING
    }

    public enum TraceMode {
        OFF,
        // Marks fade: where the engine reads now
        CURRENT,
        // Marks stay: where it has read
        ACCUMULATE
    }

    // What the controller needs from the editor and its user; tests put their own in
    interface Host {
        // The image the editor works on, or null
        Rom selectedRom();

        boolean isOpen(Rom rom);

        // Asks with one button per option; the index picked, -1 for none
        int choose(Component parent, String message, Object[] options);

        boolean confirm(Component parent, String message);

        // messageType as for JOptionPane
        void say(Component parent, String message, int messageType);

        void showStatus(String text, Color background, String toolTip, Runnable onClick);

        void background(Runnable r);

        void later(Runnable r);
    }

    private final Host host;
    private EmulatorDriver driver;
    private String port;
    private EmulatorSession session;
    private String busy;
    private String lastPort;
    private boolean live = true;
    private boolean trace;
    private boolean accumulate;

    private final Timer statusTimer;
    private long lastHitTotal;
    private long lastHitTime;
    private double hitRate;

    private final Runnable statusClick = new Runnable() {
        @Override
        public void run() {
            statusClicked(null);
        }
    };

    private EmulatorController() {
        this(new EditorHost());
    }

    EmulatorController(Host host) {
        this.host = host;
        statusTimer = new Timer(1000, new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                updateStatus();
            }
        });
    }

    public static EmulatorController getInstance() {
        return INSTANCE;
    }

    // The device types there are drivers for
    static List<EmulatorDriver> drivers() {
        List<EmulatorDriver> list = new ArrayList<EmulatorDriver>();
        list.add(new OstrichDriver());
        return list;
    }

    public boolean isConnected() {
        return driver != null;
    }

    public boolean isBusy() {
        return busy != null;
    }

    public EmulatorSession getSession() {
        return session;
    }

    public EmulatorDriver getDriver() {
        return driver;
    }

    public String getPort() {
        return port;
    }

    public boolean isLive() {
        return live;
    }

    public boolean isTrace() {
        return trace;
    }

    public boolean isAccumulate() {
        return accumulate;
    }

    public double getHitRate() {
        return hitRate;
    }

    public Link getLink() {
        if (driver == null || session == null) return Link.DISCONNECTED;
        return session.getPendingBytes() > 0 ? Link.PENDING : Link.IN_SYNC;
    }

    public TraceMode getTraceMode() {
        if (!trace) return TraceMode.OFF;
        return accumulate ? TraceMode.ACCUMULATE : TraceMode.CURRENT;
    }

    public void setTraceMode(TraceMode mode) {
        setAccumulate(mode == TraceMode.ACCUMULATE);
        setTrace(mode != TraceMode.OFF);
    }

    public void setLive(boolean live) {
        this.live = live;
        if (session != null) session.setLive(live);
        updateStatus();
    }

    public void setTrace(boolean trace) {
        this.trace = trace;
        if (session != null) session.setTrace(trace);
        updateStatus();
    }

    public void setAccumulate(boolean accumulate) {
        this.accumulate = accumulate;
        if (session != null) session.setAccumulate(accumulate);
    }

    public void clearHits() {
        if (session != null) session.clearHits();
    }

    // Asks for the device and port and connects.  The selected image is linked: at once when the emulator
    // holds it, else after the user chose which of the two takes the other's bytes.
    public void connect(final Component parent) {
        if (driver != null || busy != null) return;
        final Rom rom = selectedRom(parent);
        if (rom == null) return;

        List<EmulatorDriver> drivers = drivers();
        JComboBox driverBox = new JComboBox();
        for (EmulatorDriver d : drivers) driverBox.addItem(d.getName());
        List<String[]> ports = SerialTransport.listPorts();
        if (ports.isEmpty()) {
            host.say(parent, rb.getString("NOPORTS"), WARNING_MESSAGE);
            return;
        }
        JComboBox portBox = new JComboBox();
        int pick = -1;
        for (int i = 0; i < ports.size(); i++) {
            String[] p = ports.get(i);
            portBox.addItem(p[0] + "  " + p[1]);
            if (p[0].equals(lastPort)) pick = i;
        }
        for (int i = 0; i < ports.size() && pick < 0; i++) {
            String description = ports.get(i)[1].toLowerCase();
            if (description.contains("ostrich") && !description.contains("datalog")) pick = i;
        }
        if (pick >= 0) portBox.setSelectedIndex(pick);

        JPanel panel = new JPanel(new GridLayout(0, 2, 6, 6));
        panel.add(new JLabel(rb.getString("DEVICE")));
        panel.add(driverBox);
        panel.add(new JLabel(rb.getString("PORT")));
        panel.add(portBox);
        if (JOptionPane.showConfirmDialog(parent, panel, rb.getString("CONNECT"), OK_CANCEL_OPTION) != OK_OPTION) {
            return;
        }

        final EmulatorDriver d = drivers.get(driverBox.getSelectedIndex());
        final String portName = ports.get(portBox.getSelectedIndex())[0];
        lastPort = portName;
        setBusy(MessageFormat.format(rb.getString("CONNECTING"), portName));
        host.background(new Runnable() {
            @Override
            public void run() {
                Transport t = null;
                try {
                    t = new SerialTransport(portName);
                    d.open(t, rom.getBinary().length);
                    final byte[] contents = readAll(d);
                    host.later(new Runnable() {
                        @Override
                        public void run() {
                            setBusy(null);
                            opened(parent, d, portName, rom, contents);
                        }
                    });
                } catch (final IOException e) {
                    if (t != null) t.close();
                    host.later(new Runnable() {
                        @Override
                        public void run() {
                            setBusy(null);
                            error(parent, e);
                        }
                    });
                }
            }
        });
    }

    // The emulator answered and its contents were read
    void opened(Component parent, EmulatorDriver d, String portName, Rom rom, byte[] contents) {
        driver = d;
        port = portName;
        statusTimer.start();
        compared(parent, rom, contents, true);
    }

    public void disconnect() {
        if (session != null) {
            try {
                session.detach();
            } catch (IOException e) {
                // Closing anyway
            }
            session = null;
        }
        closed();
    }

    // Sends the selected image to the emulator and links it
    public void upload(Component parent) {
        Rom rom = selectedRom(parent);
        if (rom != null) upload(parent, rom);
    }

    // Takes the emulator's contents into the selected image and links it.  The file changes only on Save.
    public void fetch(final Component parent) {
        final Rom rom = selectedRom(parent);
        if (rom == null || !sizeFits(parent, rom)) return;
        readThen(parent, new Reader() {
            @Override
            public void read(byte[] contents) {
                if (!host.isOpen(rom)) {
                    closed();
                    return;
                }
                int differ = ImageSync.differing(rom.getBinary(), contents);
                if (differ > 0 && !host.confirm(parent, MessageFormat.format(rb.getString("FETCHCONFIRM"),
                        differ, rom.getFileName()))) {
                    if (!leaveApart(parent, rom, contents)) {
                        host.say(parent, rb.getString("APART"), WARNING_MESSAGE);
                    }
                    return;
                }
                adopt(parent, rom, contents);
            }
        });
    }

    // Reads the emulator and says how far it is from the selected image
    public void compare(final Component parent) {
        final Rom rom = selectedRom(parent);
        if (rom == null || !sizeFits(parent, rom)) return;
        readThen(parent, new Reader() {
            @Override
            public void read(byte[] contents) {
                if (host.isOpen(rom)) {
                    compared(parent, rom, contents, false);
                } else {
                    closed();
                }
            }
        });
    }

    // Sends the edits held back while Live Updates are off
    public void sendPending() {
        if (session != null) session.sendNow();
        updateStatus();
    }

    // The status bar's emulator field was clicked: do what it offers
    public void statusClicked(Component parent) {
        if (busy != null) return;
        if (getLink() == Link.PENDING) sendPending();
    }

    private interface Reader {
        void read(byte[] contents);
    }

    // Reads the emulator's whole image off the Swing thread.  The link is taken apart for the read; the reader
    // links again or closes the connection.
    private void readThen(final Component parent, final Reader reader) {
        final EmulatorDriver d = takeDriver(parent);
        if (d == null) return;
        setBusy(rb.getString("READING"));
        host.background(new Runnable() {
            @Override
            public void run() {
                try {
                    final byte[] contents = readAll(d);
                    host.later(new Runnable() {
                        @Override
                        public void run() {
                            setBusy(null);
                            if (driver != null) reader.read(contents);
                        }
                    });
                } catch (IOException e) {
                    lostLater(parent, e);
                }
            }
        });
    }

    private Rom selectedRom(Component parent) {
        Rom rom = host.selectedRom();
        if (rom == null) host.say(parent, rb.getString("NOIMAGE"), INFORMATION_MESSAGE);
        return rom;
    }

    private boolean sizeFits(Component parent, Rom rom) {
        if (driver == null || rom.getBinary().length == driver.getImageSize()) return true;
        host.say(parent, MessageFormat.format(rb.getString("WRONGSIZE"), driver.getImageSize(),
                rom.getBinary().length), WARNING_MESSAGE);
        return false;
    }

    // The emulator's contents are known: link when they are the image, else the user picks whose bytes count
    private void compared(Component parent, Rom rom, byte[] contents, boolean connecting) {
        int differ = ImageSync.differing(rom.getBinary(), contents);
        if (differ == 0) {
            link(parent, rom, contents);
            if (!connecting) {
                host.say(parent, MessageFormat.format(rb.getString("SAME"), rom.getFileName()),
                        INFORMATION_MESSAGE);
            }
            return;
        }

        boolean canStayApart = !connecting && !live;
        Object[] options = {rb.getString("UPLOAD"), rb.getString("FETCH"),
                rb.getString(canStayApart ? "CANCEL" : "DISCONNECT")};
        int choice = host.choose(parent, MessageFormat.format(rb.getString("DIFFERS"), differ,
                rom.getFileName()), options);
        if (choice == 0) {
            upload(parent, rom);
        } else if (choice == 1) {
            adopt(parent, rom, contents);
        } else if (canStayApart) {
            link(parent, rom, contents);
        } else {
            closed();
        }
    }

    // Neither side takes the other's bytes.  With Live Updates off the link goes on with the image's edits
    // held back, as before; with them on a link would send the difference at once, so the connection ends.
    // False when it ended.
    private boolean leaveApart(Component parent, Rom rom, byte[] contents) {
        if (!live) {
            link(parent, rom, contents);
            return true;
        }
        closed();
        return false;
    }

    // Makes the open image what the emulator holds, then links the two
    private void adopt(Component parent, Rom rom, byte[] contents) {
        ImageSync.loadInto(rom, contents);
        link(parent, rom, contents);
    }

    private void upload(final Component parent, final Rom rom) {
        if (!sizeFits(parent, rom)) return;
        final EmulatorDriver d = takeDriver(parent);
        if (d == null) return;
        rom.updateChecksumsQuietly();
        final byte[] image = rom.getBinary().clone();
        setBusy(rb.getString("UPLOADING"));
        host.background(new Runnable() {
            @Override
            public void run() {
                try {
                    d.write(0, image, 0, image.length);
                    host.later(new Runnable() {
                        @Override
                        public void run() {
                            setBusy(null);
                            if (host.isOpen(rom)) {
                                link(parent, rom, image);
                            } else {
                                closed();
                            }
                        }
                    });
                } catch (IOException e) {
                    lostLater(parent, e);
                }
            }
        });
    }

    private void link(final Component parent, Rom rom, byte[] contents) {
        if (driver == null) return;
        session = new EmulatorSession(driver, rom, contents);
        session.setLive(live);
        session.setTrace(trace);
        session.setAccumulate(accumulate);
        lastHitTotal = 0;
        lastHitTime = System.currentTimeMillis();
        hitRate = 0;
        session.start(new EmulatorSession.Listener() {
            @Override
            public void ended(EmulatorSession s, IOException cause) {
                if (s != session) return;
                session = null;
                if (cause != null) {
                    lost(parent, cause);
                } else {
                    // The image was closed, and there is no emulator without one
                    closed();
                }
            }
        });
        updateStatus();
    }

    // Ends the session and hands back the driver, or null after an error
    private EmulatorDriver takeDriver(Component parent) {
        if (driver == null || busy != null) return null;
        if (session != null) {
            EmulatorSession s = session;
            session = null;
            try {
                s.detach();
            } catch (IOException e) {
                lost(parent, e);
                return null;
            }
        }
        return driver;
    }

    private void lost(Component parent, IOException e) {
        session = null;
        closed();
        error(parent, e);
    }

    private void closed() {
        if (driver != null) driver.close();
        driver = null;
        port = null;
        statusTimer.stop();
        updateStatus();
    }

    private void lostLater(final Component parent, final IOException e) {
        host.later(new Runnable() {
            @Override
            public void run() {
                setBusy(null);
                lost(parent, e);
            }
        });
    }

    private void setBusy(String what) {
        busy = what;
        updateStatus();
    }

    // The emulator's state for the status bar; empty with none connected
    public String getStatusText() {
        if (busy != null) return busy;
        if (driver == null) return "";
        String device = MessageFormat.format(rb.getString("DEVICEPORT"), driver.getDescription(), port);
        if (session == null) return device;
        String state;
        if (session.getPendingBytes() > 0) {
            state = MessageFormat.format(rb.getString("STATUSPENDING"), session.getPendingBytes());
        } else {
            state = rb.getString(live ? "STATUSLIVE" : "STATUSPAUSED");
        }
        String traceText;
        if (session.getTraceProblem() != null) {
            traceText = rb.getString("STATUSNOTRACE");
        } else if (trace) {
            traceText = MessageFormat.format(rb.getString("STATUSTRACE"), Math.round(hitRate));
        } else {
            traceText = "";
        }
        return MessageFormat.format(rb.getString("STATUSLINKED"), device, session.getRom().getFileName(), state,
                traceText);
    }

    private void updateStatus() {
        if (session != null) {
            long now = System.currentTimeMillis();
            long total = session.getHitTotal();
            if (now > lastHitTime && total >= lastHitTotal) {
                hitRate = (total - lastHitTotal) * 1000.0 / (now - lastHitTime);
            }
            lastHitTotal = total;
            lastHitTime = now;
            if (session.getTraceProblem() != null && trace) trace = false;
        }
        Color color = null;
        Runnable click = null;
        String tip = null;
        if (busy == null) {
            switch (getLink()) {
            case IN_SYNC:
                color = IN_SYNC_COLOR;
                tip = rb.getString(live ? "TIPLIVE" : "TIPPAUSED");
                break;
            case PENDING:
                color = PENDING_COLOR;
                click = statusClick;
                tip = rb.getString("TIPPENDING");
                break;
            default:
                break;
            }
        }
        host.showStatus(getStatusText(), color, tip, click);
    }

    private void error(Component parent, IOException e) {
        host.say(parent, e.getMessage(), ERROR_MESSAGE);
    }

    private static byte[] readAll(EmulatorDriver d) throws IOException {
        byte[] b = new byte[d.getImageSize()];
        d.read(0, b, 0, b.length);
        return b;
    }

    // The editor's window, its status bar and the user in front of it
    private static final class EditorHost implements Host {
        @Override
        public Rom selectedRom() {
            return ECUEditorManager.getECUEditor().getLastSelectedRom();
        }

        @Override
        public boolean isOpen(Rom rom) {
            return ECUEditorManager.getECUEditor().getImages().contains(rom);
        }

        @Override
        public int choose(Component parent, String message, Object[] options) {
            int choice = JOptionPane.showOptionDialog(window(parent), message, rb.getString("TITLE"),
                    JOptionPane.DEFAULT_OPTION, WARNING_MESSAGE, null, options, options[0]);
            return choice == JOptionPane.CLOSED_OPTION ? -1 : choice;
        }

        @Override
        public boolean confirm(Component parent, String message) {
            return JOptionPane.showConfirmDialog(window(parent), message, rb.getString("TITLE"), OK_CANCEL_OPTION,
                    WARNING_MESSAGE) == OK_OPTION;
        }

        @Override
        public void say(Component parent, String message, int messageType) {
            JOptionPane.showMessageDialog(window(parent), message, rb.getString("TITLE"), messageType);
        }

        @Override
        public void showStatus(String text, Color background, String toolTip, Runnable onClick) {
            ECUEditor e = ECUEditorManager.getECUEditorWithoutCreation();
            if (e != null) e.getStatusPanel().setEmulatorStatus(text, background, toolTip, onClick);
        }

        @Override
        public void background(Runnable r) {
            Thread t = new Thread(r, "Emulator");
            t.setDaemon(true);
            t.start();
        }

        @Override
        public void later(Runnable r) {
            SwingUtilities.invokeLater(r);
        }

        private static Component window(Component parent) {
            return parent != null ? parent : ECUEditorManager.getECUEditorWithoutCreation();
        }
    }
}
