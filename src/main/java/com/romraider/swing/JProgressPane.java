/*
 * RomRaider Open-Source Tuning, Logging and Reflashing
 * Copyright (C) 2006-2020 RomRaider.com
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

package com.romraider.swing;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.ResourceBundle;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;

import com.romraider.util.ResourceUtil;

public class JProgressPane extends JPanel implements PropertyChangeListener{

    private static final long serialVersionUID = -6827936662738014543L;
    private static final ResourceBundle rb = new ResourceUtil().getBundle(
            JProgressPane.class.getName());
    JLabel label = new JLabel();
    private final JLabel emulatorLabel = new JLabel();
    private Runnable emulatorClick;
    JProgressBar progressBar = new JProgressBar(JProgressBar.HORIZONTAL, 0, 100);
    String status = "ready";
    int percent = 0;

    public JProgressPane() {

        this.setPreferredSize(new Dimension(500, 18));
        this.setLayout(new BorderLayout(1, 2));
        label.setHorizontalAlignment(JLabel.CENTER);
        label.setText(rb.getString("READY"));
        label.setFont(new Font("Tahoma", Font.PLAIN, 11));
        label.setHorizontalAlignment(JLabel.LEFT);
        progressBar.setMinimumSize(new Dimension(200, 50));
        progressBar.setValue(0);

        this.add(progressBar, BorderLayout.WEST);
        this.add(label, BorderLayout.CENTER);
        emulatorLabel.setFont(label.getFont());
        emulatorLabel.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 6));
        emulatorLabel.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (emulatorClick != null) emulatorClick.run();
            }
        });
        this.add(emulatorLabel, BorderLayout.EAST);

    }

    // The ROM emulator's state, kept apart from the changing status text
    public void setEmulatorStatus(String status) {
        setEmulatorStatus(status, null, null, null);
    }

    /**
     * The ROM emulator's state as a field of its own: the background colour
     * says how it stands (null for none), and a click runs the action the
     * text offers (null for none).
     */
    public void setEmulatorStatus(String status, Color background, String toolTip, Runnable onClick) {
        emulatorLabel.setText(status.isEmpty() ? "" : status);
        emulatorLabel.setOpaque(background != null && !status.isEmpty());
        emulatorLabel.setBackground(background);
        emulatorLabel.setForeground(background == null ? label.getForeground() : Color.BLACK);
        emulatorLabel.setToolTipText(status.isEmpty() ? null : toolTip);
        emulatorLabel.setCursor(onClick == null ? Cursor.getDefaultCursor()
                : Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        emulatorClick = onClick;
    }

    public void update(String status, int percent) {
        setStatus(status);
        progressBar.setValue(percent);
    }

    public void setStatus(String status) {
        this.status = status;
        label.setText(" " + status);  
    }

    public JProgressBar getProgressBar() {
        return this.progressBar;
    }
    
    @Override
    public void propertyChange(PropertyChangeEvent evt) {
        if("progress" == evt.getPropertyName()) {
            int progress = (Integer) evt.getNewValue();
            progressBar.setValue(progress);
            label.setText(" " + status);
        }
    }
}