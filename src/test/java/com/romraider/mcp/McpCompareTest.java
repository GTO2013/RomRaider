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

package com.romraider.mcp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Before;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import com.eclipsesource.json.JsonObject;
import com.romraider.maps.Rom;
import com.romraider.maps.Table;
import com.romraider.maps.Table2D;
import com.romraider.maps.Table3D;
import com.romraider.swing.JProgressPane;
import com.romraider.util.SettingsManager;
import com.romraider.xml.DOMRomUnmarshaller;

public class McpCompareTest {
    private static final String DEFINITION =
            "<roms><rom>"
            + "<romid><xmlid>TESTROM</xmlid><internalidaddress>0</internalidaddress>"
            + "<internalidstring>TEST</internalidstring><filesize>64b</filesize></romid>"
            + "<table name=\"Fuel\" type=\"2D\" category=\"Fuel\" storageaddress=\"0x10\" "
            + "storagetype=\"uint8\" endian=\"big\" sizey=\"4\">"
            + "<scaling units=\"ms\" expression=\"x*0.5\" to_byte=\"x/0.5\" format=\"0.0\"/>"
            + "<table type=\"Y Axis\" name=\"RPM\" storageaddress=\"0x14\" storagetype=\"uint8\">"
            + "<scaling units=\"rpm\" expression=\"x*100\" to_byte=\"x/100\" format=\"#\"/></table>"
            + "</table>"
            + "<table name=\"Timing\" type=\"3D\" category=\"Ignition\" storageaddress=\"0x24\" "
            + "storagetype=\"uint8\" endian=\"big\" sizex=\"3\" sizey=\"2\">"
            + "<table type=\"X Axis\" name=\"Load\" storageaddress=\"0x20\" storagetype=\"uint8\"/>"
            + "<table type=\"Y Axis\" name=\"Gear\" storageaddress=\"0x2A\" storagetype=\"uint8\"/>"
            + "</table>"
            + "<table name=\"Limit\" type=\"1D\" category=\"Misc\" storageaddress=\"0x30\" storagetype=\"uint8\"/>"
            + "</rom></roms>";

    private Rom stock;
    private Rom tuned;

    @Before
    public void openRoms() throws Exception {
        SettingsManager.setTesting(true);
        stock = open();
        tuned = open();
    }

    @Test
    public void sameBinsAreIdentical() throws Exception {
        JsonObject result = compare("Fuel", "auto", false, false);
        assertTrue(result.getBoolean("identical", false));
        assertEquals(0, result.getInt("cells_different", -1));
        assertNull(result.get("difference"));
        assertNull(CompareTools.difference(stock.getTableByName("Fuel"), tuned.getTableByName("Fuel")));
    }

    @Test
    public void reportsCellAndAxisDifferences() throws Exception {
        Table2D fuel = (Table2D) tuned.getTableByName("Fuel");
        fuel.getData()[2].setBinValue(24);       // 9 -> 12 ms
        fuel.getAxis().getData()[3].setBinValue(25); // 2300 -> 2500 rpm

        JsonObject result = compare("Fuel", "auto", false, false);
        assertFalse(result.getBoolean("identical", true));
        assertEquals("index", result.getString("align", null));
        assertEquals(1, result.getInt("cells_different", -1));
        assertEquals("[0,0,3,0]", result.get("difference").toString());
        assertEquals(3.0, result.get("max_difference").asObject().getDouble("difference", 0), 0);
        assertEquals(2, result.get("max_difference").asObject().getInt("x", -1));

        JsonObject axis = result.get("axis").asObject();
        assertFalse(axis.getBoolean("equal", true));
        assertEquals("[2000,2100,2200,2500]", axis.get("other_values").toString());

        JsonObject row = CompareTools.difference(stock.getTableByName("Fuel"), fuel);
        assertEquals(1, row.getInt("cells_different", -1));
        assertEquals(1, row.getInt("axis_cells_different", -1));
        assertEquals(3.0, row.getDouble("max_abs_difference", 0), 0);
    }

    @Test
    public void percentIsOfTheBaseline() throws Exception {
        tuned.getTableByName("Fuel").getData()[0].setBinValue(20); // 8 -> 10 ms
        JsonObject result = compare("Fuel", "index", true, false);
        assertEquals("[25,0,0,0]", result.get("difference").toString());
    }

    @Test
    public void threeDDifferencesAreRows() throws Exception {
        Table3D timing = (Table3D) tuned.getTableByName("Timing");
        // Row major in the file: x=1, y=1 is the fifth byte, 40
        timing.get3dData()[1][1].setBinValue(50);

        JsonObject result = compare("Timing", "auto", false, false);
        assertEquals("[[0,0,0],[0,10,0]]", result.get("difference").toString());
        assertEquals(1, result.get("max_difference").asObject().getInt("y", -1));
    }

    @Test
    public void differentSizesAlignByAxis() throws Exception {
        JsonObject spec = TableSpec.fromTable(stock.getTableByName("Fuel")).set("name", "Short").set("size", 2);
        Table shortFuel = DefinitionEditor.build(tuned, spec, new McpCall(null));
        shortFuel.populateTable(tuned);
        tuned.addTableByName(shortFuel);

        McpCall call = new McpCall(null);
        JsonObject result = CompareTools.compare(stock.getTableByName("Fuel"), shortFuel, "auto", false, false, true, call);
        tuned.unregisterTable(shortFuel);

        assertEquals("axis", result.getString("align", null));
        assertEquals("4", result.getString("size", null));
        assertEquals("2", result.getString("other_size", null));
        // Short holds 8 and 8.5 ms at 2000 and 2100 rpm and is clamped above
        assertEquals("[8,8.5,8.5,8.5]", result.get("other_values").toString());
        assertEquals("[0,0,-0.5,-1]", result.get("difference").toString());
        assertEquals(2, result.getInt("outside_other_axes", -1));
        assertFalse(call.getWarnings().isEmpty());
    }

    @Test(expected = McpException.class)
    public void indexNeedsEqualSizes() throws Exception {
        JsonObject spec = TableSpec.fromTable(stock.getTableByName("Fuel")).set("name", "Short").set("size", 2);
        Table shortFuel = DefinitionEditor.build(tuned, spec, new McpCall(null));
        shortFuel.populateTable(tuned);
        tuned.addTableByName(shortFuel);
        try {
            CompareTools.compare(stock.getTableByName("Fuel"), shortFuel, "index", false, false, false, new McpCall(null));
        } finally {
            tuned.unregisterTable(shortFuel);
        }
    }

    @Test
    public void rawComparesStoredValues() throws Exception {
        tuned.getTableByName("Limit").getData()[0].setBinValue(60);
        JsonObject result = compare("Limit", "auto", false, true);
        assertEquals("[12]", result.get("difference").toString());
        assertNull(result.get("units"));
    }

    private JsonObject compare(String table, String align, boolean percent, boolean raw) throws Exception {
        return CompareTools.compare(stock.getTableByName(table), tuned.getTableByName(table),
                align, percent, raw, false, new McpCall(null));
    }

    private static Rom open() throws Exception {
        byte[] bin = new byte[64];
        for (int i = 0; i < bin.length; i++) bin[i] = (byte) i;
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(DEFINITION.getBytes("UTF-8")));
        Element romNode = (Element) doc.getElementsByTagName("rom").item(0);
        JProgressPane progress = new JProgressPane();
        Rom rom = new DOMRomUnmarshaller().unmarshallXMLDefinition(null, doc.getDocumentElement(), romNode, bin, progress);
        rom.setDocument(doc);
        rom.populateTables(bin, progress);
        return rom;
    }
}
