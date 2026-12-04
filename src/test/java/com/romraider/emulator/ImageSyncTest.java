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
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import com.romraider.maps.Rom;
import com.romraider.maps.RomFixture;
import com.romraider.maps.Table3D;

public class ImageSyncTest {
    private static final int SIZE = 0x8000;
    private static final String X = "<scaling expression=\"x\" to_byte=\"x\" format=\"#\" coarseincrement=\"1\"/>";
    private static final String TABLES =
            "<table name=\"Map\" type=\"3D\" category=\"Ignition\" storageaddress=\"0x356\" storagetype=\"uint8\" "
            + "sizex=\"3\" sizey=\"3\">" + X
            + "<table type=\"X Axis\" name=\"Rpm\" storageaddress=\"0x350\" storagetype=\"uint8\">" + X + "</table>"
            + "<table type=\"Y Axis\" name=\"Load\" storageaddress=\"0x353\" storagetype=\"uint8\">" + X
            + "</table></table>"
            + "<table name=\"Limit\" type=\"1D\" category=\"Misc\" storageaddress=\"0x360\" storagetype=\"uint16\">"
            + X + "</table>";

    private Rom rom;

    @Before
    public void setUp() throws Exception {
        byte[] bin = RomFixture.image(SIZE);
        for (int i = 0; i < 9; i++) bin[0x356 + i] = (byte) (i + 1);
        bin[0x350] = 0;
        bin[0x351] = 10;
        bin[0x352] = 20;
        bin[0x360] = 0x12;
        bin[0x361] = 0x34;
        rom = RomFixture.load(RomFixture.rom("SYNC", SIZE, TABLES), bin);
    }

    @Test
    public void differingCountsBytesAndLengthDifference() {
        assertEquals(0, ImageSync.differing(new byte[] {1, 2, 3}, new byte[] {1, 2, 3}));
        assertEquals(2, ImageSync.differing(new byte[] {1, 2, 3}, new byte[] {0, 2, 4}));
        assertEquals(3, ImageSync.differing(new byte[] {1, 2, 3}, new byte[] {0, 2, 3, 4, 5}));
    }

    @Test
    public void loadedContentsShowInTheCellsAndTheBinary() {
        byte[] contents = rom.getBinary().clone();
        contents[0x356 + 4] = 55;
        contents[0x351] = 15;
        // Only the low byte of the 16-bit cell
        contents[0x361] = 0x35;
        // No table here
        contents[0x7000] = 0x22;

        assertEquals(4, ImageSync.loadInto(rom, contents));

        Table3D map = (Table3D) rom.getTableByName("Map");
        assertEquals(55, (int) map.get3dData()[1][1].getBinValue());
        assertEquals(5 - 1, (int) map.get3dData()[0][1].getBinValue());
        assertEquals(15, (int) map.getXAxis().getData()[1].getBinValue());
        assertEquals(0x1235, (int) rom.getTableByName("Limit").getData()[0].getBinValue());
        assertArrayEquals(contents, rom.getBinary());
        assertTrue(map.get3dData()[1][1].isModified());
    }

    @Test
    public void sameContentsChangeNothing() {
        assertEquals(0, ImageSync.loadInto(rom, rom.getBinary().clone()));
        assertEquals(5, (int) ((Table3D) rom.getTableByName("Map")).get3dData()[1][1].getBinValue());
    }

    @Test(expected = IllegalArgumentException.class)
    public void contentsOfAnotherSizeAreRefused() {
        ImageSync.loadInto(rom, new byte[SIZE / 2]);
    }
}
