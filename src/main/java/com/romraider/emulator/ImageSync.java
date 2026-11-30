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

import java.util.LinkedHashSet;
import java.util.Set;

import com.romraider.maps.DataCell;
import com.romraider.maps.Rom;

/**
 * The two directions between an open image and the emulator's contents:
 * how far they are apart, and taking the emulator's bytes into the image.
 */
public final class ImageSync {
    private ImageSync() {
    }

    // Bytes that differ; a length difference counts every missing byte
    public static int differing(byte[] a, byte[] b) {
        int n = Math.min(a.length, b.length);
        int differ = Math.abs(a.length - b.length);
        for (int i = 0; i < n; i++) if (a[i] != b[i]) differ++;
        return differ;
    }

    /**
     * Makes the open image hold the given bytes: the binary is overwritten
     * and every loaded cell over a changed byte takes its new value, so the
     * table frames show it and Save writes it.  Returns the bytes changed.
     */
    public static int loadInto(Rom rom, byte[] contents) {
        byte[] bin = rom.getBinary();
        if (contents.length != bin.length) {
            throw new IllegalArgumentException("Image is " + bin.length + " bytes, contents " + contents.length);
        }
        Set<DataCell> cells = new LinkedHashSet<DataCell>();
        int changed = 0;
        for (int i = 0; i < bin.length; i++) {
            if (bin[i] == contents[i]) continue;
            changed++;
            // A cell of up to 4 bytes can start before the changed byte
            for (int start = Math.max(0, i - 3); start <= i; start++) {
                for (DataCell cell : rom.getCellsAt(start)) {
                    if (start + cell.getTable().getStorageByteLength() > i) cells.add(cell);
                }
            }
        }
        System.arraycopy(contents, 0, bin, 0, bin.length);
        for (DataCell cell : cells) cell.updateBinValueFromMemory();
        return changed;
    }
}
