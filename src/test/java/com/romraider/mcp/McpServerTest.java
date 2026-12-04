/*
 * RomRaider Open-Source Tuning, Logging and Reflashing
 * Copyright (C) 2006-2026 RomRaider.com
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
import static org.junit.Assert.assertNull;

import java.io.ByteArrayInputStream;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Test;
import org.w3c.dom.Document;

import com.eclipsesource.json.Json;
import com.eclipsesource.json.JsonObject;
import com.romraider.maps.Rom;
import com.romraider.maps.Table;
import com.romraider.swing.JProgressPane;
import com.romraider.util.SettingsManager;
import com.romraider.xml.DOMRomUnmarshaller;

public class McpServerTest {
    // Fuel: 4 cells at 0x10 in steps of 0.5 ms, over an RPM axis at 0x14 in steps of 100 rpm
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
            + "</rom></roms>";

    @Test
    public void answersTheProtocol() {
        McpServer server = McpServer.getInstance();
        JsonObject initialized = server.handleMessage(Json.parse(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\"}}"))
                .asObject().get("result").asObject();
        assertEquals("2025-03-26", initialized.get("protocolVersion").asString());

        JsonObject listed = server.handleMessage(Json.parse("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"))
                .asObject().get("result").asObject();
        assertEquals(11, listed.get("tools").asArray().size());

        assertNull(server.handleMessage(Json.parse("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}")));
        assertEquals(-32601, server.handleMessage(Json.parse("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"nope\"}"))
                .asObject().get("error").asObject().get("code").asInt());
    }

    @Test
    public void readsWritesAndReportsChanges() throws Exception {
        SettingsManager.setTesting(true);
        byte[] bin = new byte[64];
        for (int i = 0; i < bin.length; i++) bin[i] = (byte) i;
        System.arraycopy("TEST".getBytes("US-ASCII"), 0, bin, 0, 4);

        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(DEFINITION.getBytes("UTF-8")));
        JProgressPane progress = new JProgressPane();
        Rom rom = new DOMRomUnmarshaller().unmarshallXMLDefinition(null, doc.getDocumentElement(),
                doc.getElementsByTagName("rom").item(0), bin, progress);
        rom.populateTables(bin, progress);
        Table fuel = rom.getTableByName("Fuel");

        JsonObject read = McpTools.read(fuel, false);
        assertEquals("ms", read.get("units").asString());
        assertEquals("[8,8.5,9,9.5]", read.get("values").toString());
        assertEquals("[2000,2100,2200,2300]", read.get("axis").asObject().get("values").toString());

        JsonObject written = McpTools.write(fuel, Json.parse("{\"values\":[8,12,null,9.5]}").asObject());
        assertEquals(1, written.get("changed_cells").asInt());
        assertEquals("[8,12,9,9.5]", written.get("values").toString());
        assertEquals(24, rom.getBinary()[0x11]);

        McpTools.write(fuel, Json.parse("{\"axis\":\"x\",\"cells\":[{\"x\":3,\"value\":2500}]}").asObject());
        assertEquals(25, rom.getBinary()[0x17]);

        assertEquals("[{\"axis\":\"x\",\"x\":3,\"original\":2300,\"current\":2500},"
                + "{\"x\":1,\"original\":8.5,\"current\":12}]", McpTools.modified(fuel).get("cells").toString());
    }
}
