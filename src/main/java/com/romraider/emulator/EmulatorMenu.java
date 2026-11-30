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

import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.util.ResourceBundle;

import javax.swing.ButtonGroup;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;

import com.romraider.editor.ecu.ECUEditorManager;
import com.romraider.emulator.EmulatorController.TraceMode;
import com.romraider.util.ResourceUtil;

// The editor's Emulator menu
public final class EmulatorMenu extends JMenu implements ActionListener, MenuListener {
    private static final long serialVersionUID = 1L;
    private static final ResourceBundle rb = new ResourceUtil().getBundle(EmulatorMenu.class.getName());

    private final JMenuItem connect = new JMenuItem(rb.getString("CONNECT"));
    private final JMenuItem disconnect = new JMenuItem(rb.getString("DISCONNECT"));
    private final JCheckBoxMenuItem live = new JCheckBoxMenuItem(rb.getString("LIVE"));
    private final JMenuItem upload = new JMenuItem(rb.getString("UPLOAD"));
    private final JMenuItem fetch = new JMenuItem(rb.getString("FETCH"));
    private final JMenuItem compare = new JMenuItem(rb.getString("COMPARE"));
    private final JMenu trace = new JMenu(rb.getString("TRACE"));
    private final JRadioButtonMenuItem traceOff = new JRadioButtonMenuItem(rb.getString("TRACEOFF"));
    private final JRadioButtonMenuItem traceCurrent = new JRadioButtonMenuItem(rb.getString("TRACECURRENT"));
    private final JRadioButtonMenuItem traceAccumulate = new JRadioButtonMenuItem(rb.getString("TRACEACCUMULATE"));
    private final JMenuItem clearHits = new JMenuItem(rb.getString("CLEARHITS"));

    public EmulatorMenu() {
        super(rb.getString("EMULATOR"));
        setMnemonic('M');
        addItem(this, connect, 'C');
        addItem(this, disconnect, 'D');
        addSeparator();
        addItem(this, live, 'L');
        addItem(this, upload, 'U');
        addItem(this, fetch, 'E');
        addItem(this, compare, 'W');
        addSeparator();
        trace.setMnemonic('T');
        add(trace);
        ButtonGroup modes = new ButtonGroup();
        modes.add(traceOff);
        modes.add(traceCurrent);
        modes.add(traceAccumulate);
        addItem(trace, traceOff, 'O');
        addItem(trace, traceCurrent, 'C');
        addItem(trace, traceAccumulate, 'A');
        addItem(this, clearHits, 'H');
        addMenuListener(this);
        update();
    }

    private void addItem(JMenu menu, JMenuItem item, char mnemonic) {
        item.setMnemonic(mnemonic);
        item.addActionListener(this);
        menu.add(item);
    }

    private static EmulatorController controller() {
        return EmulatorController.getInstance();
    }

    private void update() {
        EmulatorController c = controller();
        boolean ready = !c.isBusy() && c.isConnected();
        connect.setEnabled(!c.isBusy() && !c.isConnected());
        disconnect.setEnabled(c.isConnected());
        upload.setEnabled(ready);
        fetch.setEnabled(ready);
        compare.setEnabled(ready);
        live.setSelected(c.isLive());
        TraceMode mode = c.getTraceMode();
        traceOff.setSelected(mode == TraceMode.OFF);
        traceCurrent.setSelected(mode == TraceMode.CURRENT);
        traceAccumulate.setSelected(mode == TraceMode.ACCUMULATE);
        clearHits.setEnabled(mode != TraceMode.OFF);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        EmulatorController c = controller();
        Object s = e.getSource();
        java.awt.Component parent = SwingUtilities.getWindowAncestor(this);
        if (parent == null) parent = ECUEditorManager.getECUEditor();
        if (s == connect) {
            c.connect(parent);
        } else if (s == disconnect) {
            c.disconnect();
        } else if (s == live) {
            c.setLive(live.isSelected());
        } else if (s == upload) {
            c.upload(parent);
        } else if (s == fetch) {
            c.fetch(parent);
        } else if (s == compare) {
            c.compare(parent);
        } else if (s == traceOff) {
            c.setTraceMode(TraceMode.OFF);
        } else if (s == traceCurrent) {
            c.setTraceMode(TraceMode.CURRENT);
        } else if (s == traceAccumulate) {
            c.setTraceMode(TraceMode.ACCUMULATE);
        } else if (s == clearHits) {
            c.clearHits();
        }
    }

    @Override
    public void menuSelected(MenuEvent e) {
        update();
    }

    @Override
    public void menuDeselected(MenuEvent e) {
    }

    @Override
    public void menuCanceled(MenuEvent e) {
    }
}
