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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.awt.Color;
import java.awt.Component;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Callable;

import javax.swing.SwingUtilities;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.romraider.emulator.EmulatorController.Link;
import com.romraider.emulator.EmulatorController.TraceMode;
import com.romraider.maps.DataCell;
import com.romraider.maps.Rom;
import com.romraider.maps.RomFixture;
import com.romraider.maps.Table3D;

/**
 * The controller's ways between an image and the emulator, with the editor
 * and the user replaced: every question is answered from a script, and work
 * meant for other threads runs at once.  The controller is used on the Swing
 * thread, as in the editor.
 */
public class EmulatorControllerTest {
    private static final int SIZE = 0x8000;
    private static final int MAP = 0x356;
    private static final int UPLOAD = 0;
    private static final int FETCH = 1;
    private static final int NEITHER = 2;
    private static final String X = "<scaling expression=\"x\" to_byte=\"x\" format=\"#\" coarseincrement=\"1\"/>";
    private static final String TABLES =
            "<table name=\"Map\" type=\"3D\" category=\"Ignition\" storageaddress=\"0x356\" storagetype=\"uint8\" "
            + "sizex=\"3\" sizey=\"3\">" + X
            + "<table type=\"X Axis\" name=\"Rpm\" storageaddress=\"0x350\" storagetype=\"uint8\">" + X + "</table>"
            + "<table type=\"Y Axis\" name=\"Load\" storageaddress=\"0x353\" storagetype=\"uint8\">" + X
            + "</table></table>";

    private static final class Host implements EmulatorController.Host {
        Rom selected;
        boolean open = true;
        final Deque<Integer> answers = new ArrayDeque<Integer>();
        boolean confirm = true;
        final List<String> asked = Collections.synchronizedList(new ArrayList<String>());
        final List<String> confirmed = Collections.synchronizedList(new ArrayList<String>());
        final List<String> said = Collections.synchronizedList(new ArrayList<String>());
        volatile String status = "";
        volatile Color color;
        volatile Runnable click;

        @Override
        public Rom selectedRom() {
            return selected;
        }

        @Override
        public boolean isOpen(Rom rom) {
            return open;
        }

        @Override
        public int choose(Component parent, String message, Object[] options) {
            asked.add(message);
            return answers.isEmpty() ? -1 : answers.poll();
        }

        @Override
        public boolean confirm(Component parent, String message) {
            confirmed.add(message);
            return confirm;
        }

        @Override
        public void say(Component parent, String message, int messageType) {
            said.add(message);
        }

        @Override
        public void showStatus(String text, Color background, String toolTip, Runnable onClick) {
            status = text;
            color = background;
            click = onClick;
        }

        @Override
        public void background(Runnable r) {
            r.run();
        }

        @Override
        public void later(Runnable r) {
            r.run();
        }
    }

    private Rom rom;
    private FakeOstrich dev;
    private OstrichDriver driver;
    private Host host;
    private EmulatorController controller;

    @Before
    public void setUp() throws Exception {
        rom = load(SIZE, "CTRL");
        dev = new FakeOstrich(SIZE);
        System.arraycopy(rom.getBinary(), 0, dev.mem, 0, SIZE);
        driver = new OstrichDriver();
        driver.open(dev, SIZE);
        dev.commands.clear();
        host = new Host();
        host.selected = rom;
        controller = new EmulatorController(host);
    }

    @After
    public void tearDown() throws Exception {
        edt(new Runnable() {
            @Override
            public void run() {
                controller.disconnect();
            }
        });
    }

    private static Rom load(int size, String id) throws Exception {
        byte[] bin = RomFixture.image(size);
        for (int i = 0; i < 9; i++) bin[MAP + i] = (byte) (i + 1);
        Rom loaded = RomFixture.load(RomFixture.rom(id, size, TABLES), bin);
        loaded.setFullFileName(new java.io.File(id + ".bin"));
        return loaded;
    }

    private static void edt(Runnable r) throws Exception {
        SwingUtilities.invokeAndWait(r);
    }

    // What connect() does once the device answered: its contents are read and compared
    private void open() throws Exception {
        edt(new Runnable() {
            @Override
            public void run() {
                controller.opened(null, driver, "TEST", rom, dev.mem.clone());
            }
        });
    }

    private void edit(final int x, final int y, final int value) throws Exception {
        edt(new Runnable() {
            @Override
            public void run() {
                try {
                    cell(x, y).setBinValue(value);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        });
    }

    private DataCell cell(int x, int y) {
        return ((Table3D) rom.getTableByName("Map")).get3dData()[x][y];
    }

    private void setLive(final boolean live) throws Exception {
        edt(new Runnable() {
            @Override
            public void run() {
                controller.setLive(live);
            }
        });
    }

    private void compare() throws Exception {
        edt(new Runnable() {
            @Override
            public void run() {
                controller.compare(null);
            }
        });
    }

    private Link link() throws Exception {
        final Link[] l = new Link[1];
        edt(new Runnable() {
            @Override
            public void run() {
                l[0] = controller.getLink();
            }
        });
        return l[0];
    }

    private int deviceWrites() {
        int n = 0;
        for (byte[] c : new ArrayList<byte[]>(dev.commands)) {
            if (c[0] == 'W' || (c[0] == 'Z' && c[1] == 'W')) n++;
        }
        return n;
    }

    private static void waitFor(Callable<Boolean> condition) throws Exception {
        long end = System.currentTimeMillis() + 5000;
        while (!condition.call()) {
            assertTrue("Timed out", System.currentTimeMillis() < end);
            Thread.sleep(20);
        }
    }

    private void waitForDevice(final int offset, final int value) throws Exception {
        waitFor(new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return (dev.mem[offset] & 0xFF) == value;
            }
        });
    }

    private void waitForLink(final Link wanted) throws Exception {
        waitFor(new Callable<Boolean>() {
            @Override
            public Boolean call() throws Exception {
                return link() == wanted;
            }
        });
    }

    @Test
    public void emulatorHoldingTheImageIsLinkedWithoutAQuestion() throws Exception {
        open();
        assertEquals(Link.IN_SYNC, link());
        assertTrue(host.asked.isEmpty());
        assertNotNull(host.color);
        assertNull(host.click);
        assertTrue(host.status.contains(rom.getFileName()));

        edit(1, 1, 55);
        waitForDevice(MAP + 4, 55);
    }

    @Test
    public void differentContentsAskAndUploadSendsTheImage() throws Exception {
        dev.mem[MAP] = 9;
        dev.mem[0x7000] = 9;
        host.answers.add(UPLOAD);
        open();

        assertEquals(1, host.asked.size());
        assertArrayEquals(rom.getBinary(), dev.mem);
        assertEquals(Link.IN_SYNC, link());
        edit(0, 0, 44);
        waitForDevice(MAP, 44);
    }

    @Test
    public void differentContentsAskAndLoadTakesThemIntoTheOpenImage() throws Exception {
        dev.mem[MAP + 4] = 55;
        dev.mem[0x7000] = 9;
        host.answers.add(FETCH);
        open();

        // Asked once: the choice was the consent
        assertEquals(1, host.asked.size());
        assertTrue(host.confirmed.isEmpty());
        assertEquals(55, (int) cell(1, 1).getBinValue());
        assertArrayEquals(dev.mem, rom.getBinary());
        assertEquals(0, deviceWrites());
        assertEquals(Link.IN_SYNC, link());

        edit(1, 1, 56);
        waitForDevice(MAP + 4, 56);
    }

    @Test
    public void refusingBothWaysEndsTheConnection() throws Exception {
        dev.mem[MAP] = 9;
        host.answers.add(NEITHER);
        open();

        assertEquals(Link.DISCONNECTED, link());
        assertFalse(controller.isConnected());
        assertEquals("", host.status);
        assertEquals(0, deviceWrites());
        assertEquals(9, dev.mem[MAP]);
        assertEquals(1, (int) cell(0, 0).getBinValue());
    }

    @Test
    public void closingTheQuestionEndsTheConnectionToo() throws Exception {
        dev.mem[MAP] = 9;
        open();
        assertEquals(1, host.asked.size());
        assertFalse(controller.isConnected());
    }

    @Test
    public void connectingNeverLeavesADifferenceEvenWithLiveUpdatesOff() throws Exception {
        setLive(false);
        dev.mem[MAP] = 9;
        host.answers.add(NEITHER);
        open();
        assertFalse(controller.isConnected());
        assertEquals(0, deviceWrites());
    }

    @Test
    public void uploadOfAnImageClosedMeanwhileEndsTheConnection() throws Exception {
        dev.mem[MAP] = 9;
        host.answers.add(UPLOAD);
        host.open = false;
        open();
        assertFalse(controller.isConnected());
    }

    @Test
    public void compareOfALinkedImageKeepsTheLink() throws Exception {
        open();
        compare();
        assertEquals(Link.IN_SYNC, link());
        assertEquals(1, host.said.size());
        assertTrue(host.asked.isEmpty());
    }

    @Test
    public void heldBackEditsShowAsPendingAndAClickSendsThem() throws Exception {
        open();
        setLive(false);
        edit(2, 2, 90);
        edit(0, 0, 91);
        waitFor(new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return controller.getSession().getPendingBytes() == 2 && host.click != null;
            }
        });
        assertEquals(Link.PENDING, link());
        assertEquals(9, dev.mem[MAP + 8]);

        edt(host.click);
        waitForDevice(MAP + 8, 90);
        waitForDevice(MAP, 91);
        waitForLink(Link.IN_SYNC);
        assertArrayEquals(rom.getBinary(), dev.mem);
        assertFalse(controller.isLive());
    }

    @Test
    public void compareWithHeldBackEditsCanBeCancelledAndKeepsThem() throws Exception {
        open();
        setLive(false);
        edit(0, 0, 77);
        host.answers.add(NEITHER);
        compare();

        assertEquals(1, host.asked.size());
        assertEquals(Link.PENDING, link());
        assertEquals(77, (int) cell(0, 0).getBinValue());
        assertEquals(1, dev.mem[MAP]);
        assertEquals(0, deviceWrites());
    }

    @Test
    public void emulatorChangedBehindALiveLinkIsNotOverwrittenByRefusing() throws Exception {
        open();
        // Written by something else than the editor
        dev.mem[0x7000] = 5;
        host.answers.add(NEITHER);
        compare();

        assertFalse(controller.isConnected());
        assertEquals(5, dev.mem[0x7000]);
        assertEquals(0, deviceWrites());
    }

    @Test
    public void refusedLoadOverALiveLinkThatDiffersEndsTheConnectionWithAMessage() throws Exception {
        open();
        dev.mem[0x7000] = 5;
        host.confirm = false;
        edt(new Runnable() {
            @Override
            public void run() {
                controller.fetch(null);
            }
        });
        assertFalse(controller.isConnected());
        assertEquals(1, host.said.size());
        assertEquals(0, rom.getBinary()[0x7000]);
        assertEquals(0, deviceWrites());
    }

    @Test
    public void loadIntoTheImageAsksBeforeEditsAreReplaced() throws Exception {
        setLive(false);
        open();
        edit(0, 0, 77);
        Runnable fetch = new Runnable() {
            @Override
            public void run() {
                controller.fetch(null);
            }
        };

        host.confirm = false;
        edt(fetch);
        assertEquals(1, host.confirmed.size());
        assertEquals(77, (int) cell(0, 0).getBinValue());
        // Still linked, the edit still held back
        assertEquals(Link.PENDING, link());

        host.confirm = true;
        edt(fetch);
        assertEquals(2, host.confirmed.size());
        assertEquals(1, (int) cell(0, 0).getBinValue());
        assertArrayEquals(dev.mem, rom.getBinary());
        assertEquals(Link.IN_SYNC, link());
        assertEquals(0, deviceWrites());
    }

    @Test
    public void loadOfTheSameContentsAsksNothing() throws Exception {
        open();
        edt(new Runnable() {
            @Override
            public void run() {
                controller.fetch(null);
            }
        });
        assertTrue(host.confirmed.isEmpty());
        assertEquals(Link.IN_SYNC, link());
    }

    @Test
    public void imageOfAnotherSizeIsRefusedAndTheLinkStays() throws Exception {
        open();
        host.selected = load(SIZE * 2, "BIG");
        edt(new Runnable() {
            @Override
            public void run() {
                controller.upload(null);
                controller.fetch(null);
                controller.compare(null);
            }
        });
        assertEquals(3, host.said.size());
        assertEquals(Link.IN_SYNC, link());
        assertEquals(0, deviceWrites());
        host.selected = rom;
    }

    @Test
    public void emulatorThatStopsAnsweringIsDisconnectedWithAMessage() throws Exception {
        open();
        dev.corruptReads = true;
        compare();
        assertEquals(Link.DISCONNECTED, link());
        assertEquals(1, host.said.size());
        assertEquals("", host.status);
    }

    @Test
    public void traceModesMapOntoTraceAndAccumulate() throws Exception {
        edt(new Runnable() {
            @Override
            public void run() {
                assertEquals(TraceMode.OFF, controller.getTraceMode());
                controller.setTraceMode(TraceMode.CURRENT);
                assertTrue(controller.isTrace());
                assertFalse(controller.isAccumulate());
                controller.setTraceMode(TraceMode.ACCUMULATE);
                assertTrue(controller.isTrace());
                assertTrue(controller.isAccumulate());
                assertEquals(TraceMode.ACCUMULATE, controller.getTraceMode());
                controller.setTraceMode(TraceMode.OFF);
                assertFalse(controller.isTrace());
                assertEquals(TraceMode.OFF, controller.getTraceMode());
            }
        });
        assertEquals(Arrays.asList(), host.asked);
    }
}
