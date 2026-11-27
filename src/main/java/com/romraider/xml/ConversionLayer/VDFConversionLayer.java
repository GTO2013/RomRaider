/*
 * RomRaider Open-Source Tuning, Logging and Reflashing
 * Copyright (C) 2006-2023 RomRaider.com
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

package com.romraider.xml.ConversionLayer;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import org.apache.log4j.Logger;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/*
 * Converts the binary definition files of the JET Dynamic Spectrum Tuner (.jdf)
 * and the CATS Tuner (.vdf) to a RomRaider definition.
 *
 * File layout (all values little endian):
 *   0x0000  header, 0x25E0 bytes
 *           0x0004 u16       number of table records
 *           0x0008 char[15]  definition name
 *           0x001C u16       layout of the diagnostics, see dtcMode
 *           0x020E char[20]  name of the axis label file (.tff) next to the definition
 *           0x0222 4 x 25 category names of 40 chars each (switches, constants, tables, diagnostics)
 *           0x11C2 3 x 25 u16 number of records per category (switches, constants, diagnostics)
 *   0x25E0  records, the first byte of each one is its type
 *   end - 52 * tables
 *           u16 per table record: index of its table category, starting at 1
 *           char[50] per table record: menu name
 *
 * The data in the ROM is big endian and the addresses are offsets in the binary.
 */
public class VDFConversionLayer extends ConversionLayer {
    private static final Logger LOGGER = Logger.getLogger(VDFConversionLayer.class);

    private static final int TYPE_SWITCH = 0x1;
    private static final int TYPE_SCALAR = 0x2;
    private static final int TYPE_TABLE_UINT8 = 0x3;
    private static final int TYPE_TABLE_UINT16 = 0x4;
    private static final int TYPE_TABLE_INT8 = 0x6;
    private static final int TYPE_TABLE_INT16 = 0x7;
    private static final int TYPE_DTC = 0x9;
    private static final int TYPE_TABLE_UINT32 = 0xC;
    private static final int TYPE_TABLE_FLOAT = 0xE;

    private static final int SIZE_SWITCH = 0x230;
    private static final int SIZE_SCALAR = 0x279;
    private static final int SIZE_TABLE = 0x2BC;
    private static final int SIZE_DTC = 0x234;

    private static final int HEADER_SIZE = 0x25E0;
    private static final int OFFSET_TABLE_COUNT = 0x4;
    private static final int OFFSET_DTC_MODE = 0x1C;
    private static final int OFFSET_NAME = 0x8;
    private static final int OFFSET_TTF_NAME = 0x20E;
    private static final int OFFSET_SWITCH_CATEGORIES = 0x222;
    private static final int OFFSET_CONSTANT_CATEGORIES = 0x60A;
    private static final int OFFSET_TABLE_CATEGORIES = 0x9F2;
    private static final int OFFSET_DIAGNOSTIC_CATEGORIES = 0xDDA;
    private static final int OFFSET_CATEGORY_COUNTS = 0x11C2;
    private static final int MAX_CATEGORIES = 25;
    private static final int CATEGORY_NAME_LENGTH = 0x28;
    private static final int TRAILER_SIZE_PER_TABLE = 2 + 0x32;
    private static final int TTF_ENTRY_SIZE = 0x200;

    private static final int DTC_MODE_ENABLE_AND_TYPE = 1;
    private static final int DTC_MODE_SINGLE_BYTE = 2;
    private static final int DTC_MODE_FOUR_ARRAYS = 3;
    private static final int DTC_MODE_SPLIT_ARRAYS = 4;
    private static final int DTC_MODE_BYTE_5 = 5;
    private static final int DTC_MODE_BYTE_6 = 6;

    private static final Pattern DTC_CODE = Pattern.compile("(\\(\\w?.*\\))");

    // Per conversion state
    private byte[] data;
    private Document doc;
    private Element romNode;
    private List<String> axisLabels = new ArrayList<String>();
    private Categories switchCategories;
    private Categories constantCategories;
    private Categories diagnosticCategories;
    private List<String> tableCategories;
    private int tableMapOffset;
    private int dtcMode;

    // Categories whose items are stored consecutively, the count of items is in the header
    private static class Categories {
        final List<String> names;
        final List<Integer> ends = new ArrayList<Integer>();

        Categories(List<String> names, byte[] data, int countOffset) {
            this.names = names;
            int end = 0;
            for (int i = 0; i < names.size(); i++) {
                end += u16(data, countOffset + i * 2);
                ends.add(end);
            }
        }

        String get(int index) {
            for (int i = 0; i < ends.size(); i++) {
                if (index < ends.get(i)) {
                    return names.get(i);
                }
            }
            return "";
        }
    }

    @Override
    public String getDefinitionPickerInfo() {
        return "";
    }

    @Override
    public String getRegexFileNameFilter() {
        return "(?i)^.*\\.(vdf|jdf)$";
    }

    @Override
    public Document convertToDocumentTree(File f) throws Exception {
        byte[] fileData = new byte[(int) f.length()];
        DataInputStream dis = new DataInputStream(new FileInputStream(f));
        try {
            dis.readFully(fileData);
        } finally {
            dis.close();
        }

        doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
        data = fileData;
        parse(f);
        return doc;
    }

    private void parse(File f) throws IOException {
        if (data.length < HEADER_SIZE) {
            throw new IOException(f.getName() + " is too short for a VDF/JDF definition");
        }

        int tableCount = u16(data, OFFSET_TABLE_COUNT);
        int recordsEnd = data.length - tableCount * TRAILER_SIZE_PER_TABLE;
        if (recordsEnd < HEADER_SIZE) {
            throw new IOException(f.getName() + " declares " + tableCount + " tables, more than the file holds");
        }
        tableMapOffset = recordsEnd;
        dtcMode = dtcMode(data, f.getName());
        if (dtcMode < DTC_MODE_ENABLE_AND_TYPE || dtcMode > DTC_MODE_BYTE_6) {
            LOGGER.warn("Unknown DTC layout " + dtcMode + " in " + f.getName() + ", using layout 1");
        }

        createStartDocument();
        loadAxisLabels(f);
        switchCategories = new Categories(readNames(OFFSET_SWITCH_CATEGORIES), data, OFFSET_CATEGORY_COUNTS);
        constantCategories = new Categories(readNames(OFFSET_CONSTANT_CATEGORIES), data,
                OFFSET_CATEGORY_COUNTS + MAX_CATEGORIES * 2);
        diagnosticCategories = new Categories(readNames(OFFSET_DIAGNOSTIC_CATEGORIES), data,
                OFFSET_CATEGORY_COUNTS + MAX_CATEGORIES * 4);
        tableCategories = readNames(OFFSET_TABLE_CATEGORIES);

        // Every record counts for the category assignment, also the ones which are skipped
        int switchIndex = 0;
        int scalarIndex = 0;
        int tableIndex = 0;
        int dtcIndex = 0;
        int pos = HEADER_SIZE;

        while (pos < recordsEnd) {
            int type = data[pos] & 0xFF;
            int size = recordSize(type);

            if (size < 0 || pos + size > recordsEnd) {
                LOGGER.warn(String.format("Unknown VDF record type 0x%X at 0x%X, the remaining records are skipped",
                        type, pos));
                break;
            }

            int r = pos;
            switch (type) {
            case TYPE_SWITCH:
                parseSwitch(r, switchCategories.get(switchIndex++));
                break;
            case TYPE_SCALAR:
                parseScalar(r, constantCategories.get(scalarIndex++));
                break;
            case TYPE_DTC:
                parseDTC(r, diagnosticCategories.get(dtcIndex++));
                break;
            default:
                parseTable(r, type, getTableCategory(tableIndex++));
            }
            pos += size;
        }

        if (tableIndex != tableCount) {
            LOGGER.warn("VDF definition declares " + tableCount + " tables but contains " + tableIndex);
        }
    }

    private static int recordSize(int type) {
        switch (type) {
        case TYPE_SWITCH:
            return SIZE_SWITCH;
        case TYPE_SCALAR:
            return SIZE_SCALAR;
        case TYPE_DTC:
            return SIZE_DTC;
        case TYPE_TABLE_UINT8:
        case TYPE_TABLE_UINT16:
        case TYPE_TABLE_INT8:
        case TYPE_TABLE_INT16:
        case TYPE_TABLE_UINT32:
        case TYPE_TABLE_FLOAT:
            return SIZE_TABLE;
        default:
            return -1;
        }
    }

    private void createStartDocument() {
        Element roms = doc.createElement("roms");
        romNode = doc.createElement("rom");
        Element romID = doc.createElement("romid");

        Element idAddress = doc.createElement("internalidaddress");
        idAddress.setTextContent("-1");
        Element idString = doc.createElement("internalidstring");
        idString.setTextContent("force");

        // The addresses in the definition are offsets in the binary
        Element offset = doc.createElement("offset");
        offset.setTextContent("0x0");

        Element xmlID = doc.createElement("xmlid");
        xmlID.setTextContent(text(OFFSET_NAME, 0xF));

        romID.appendChild(idAddress);
        romID.appendChild(idString);
        romID.appendChild(offset);
        romID.appendChild(xmlID);

        romNode.appendChild(romID);
        roms.appendChild(romNode);
        doc.appendChild(roms);
    }

    private List<String> readNames(int start) {
        List<String> names = new ArrayList<String>();
        for (int i = 0; i < MAX_CATEGORIES; i++) {
            String name = text(start + i * CATEGORY_NAME_LENGTH, CATEGORY_NAME_LENGTH);
            if (name.isEmpty()) {
                break;
            }
            names.add(name);
        }
        return names;
    }

    private String getTableCategory(int tableIndex) {
        int index = u16(data, tableMapOffset + tableIndex * 2) - 1;
        String category = index >= 0 && index < tableCategories.size() ? tableCategories.get(index) : "";
        return "Tables//" + category;
    }

    private void loadAxisLabels(File f) {
        String ttfName = text(OFFSET_TTF_NAME, 0x14);
        if (ttfName.isEmpty()) {
            return;
        }

        File ttfFile = findFile(f.getAbsoluteFile().getParentFile(), ttfName + ".tff");
        if (ttfFile == null) {
            LOGGER.warn("Axis label file " + ttfName + ".tff not found next to " + f.getName()
                    + ", the axes are left empty");
            return;
        }

        LOGGER.info("Loading axis label file " + ttfFile.getAbsolutePath());
        byte[] ttfData = new byte[(int) ttfFile.length()];
        try {
            DataInputStream dis = new DataInputStream(new FileInputStream(ttfFile));
            try {
                dis.readFully(ttfData);
            } finally {
                dis.close();
            }
        } catch (IOException e) {
            LOGGER.warn("Failed to load axis label file " + ttfFile.getAbsolutePath(), e);
            return;
        }

        for (int i = 0; i + TTF_ENTRY_SIZE <= ttfData.length; i += TTF_ENTRY_SIZE) {
            axisLabels.add(new String(ttfData, i, TTF_ENTRY_SIZE).trim());
        }
    }

    // The files come from Windows, so the case of the name might not match
    private static File findFile(File dir, String name) {
        if (dir == null) {
            return null;
        }
        File exact = new File(dir, name);
        if (exact.isFile()) {
            return exact;
        }
        File[] files = dir.listFiles();
        if (files != null) {
            for (File candidate : files) {
                if (candidate.isFile() && candidate.getName().equalsIgnoreCase(name)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private void parseSwitch(int r, String category) {
        String name = text(r + 4, 0x32);
        if (name.isEmpty()) {
            return;
        }

        long address = u32(data, r + 0x36);
        int mask = data[r + 0x3A] & 0xFF;
        romNode.appendChild(createBitSwitch(name, "Switches//" + category, address, mask));
    }

    // A switch is a bit (or the whole byte for a mask of 0xFF) which is set when the switch is on
    private Element createBitSwitch(String name, String category, long address, int mask) {
        if (mask == 0) {
            mask = 0xFF;
        }

        Element table = createSingleByte(name, category, address);
        if (mask != 0xFF) {
            table.setAttribute("mask", Integer.toHexString(mask).toUpperCase());
        }
        table.appendChild(createState("On", mask >> Integer.numberOfTrailingZeros(mask)));
        table.appendChild(createState("Off", 0));
        return table;
    }

    private Element createSingleByte(String name, String category, long address) {
        Element table = doc.createElement("table");
        table.setAttribute("name", name);
        table.setAttribute("category", category);
        table.setAttribute("storageaddress", "0x" + Long.toHexString(address));
        table.setAttribute("endian", "big");
        table.setAttribute("storagetype", "uint8");
        table.setAttribute("sizey", "1");
        table.setAttribute("type", "Switch");
        return table;
    }

    private Element createState(String name, int value) {
        Element state = doc.createElement("state");
        state.setAttribute("name", name);
        state.setAttribute("data", Integer.toString(value));
        return state;
    }

    private static String scalarStorageType(int type) {
        switch (type) {
        case 0x0:
            return "uint8";
        case 0x1:
        case 0x2:
            return "uint16";
        case 0x3:
            return "int8";
        case 0x4:
            return "int16";
        case 0x5:
        case 0xD:
            return "int32";
        case 0xB:
            return "uint32";
        case 0xF:
            return "float";
        default:
            return null;
        }
    }

    private void parseScalar(int r, String category) {
        String name = text(r + 4, 0x30);
        if (name.isEmpty()) {
            return;
        }

        int type = data[r + 2] & 0xFF;
        String storageType = scalarStorageType(type);
        if (storageType == null) {
            LOGGER.warn(String.format("Skipping constant %s with unknown data type 0x%X", name, type));
            return;
        }

        String unit = text(r + 0x34, 0xF);
        float scalar = f32(data, r + 0x49);
        float offset = f32(data, r + 0x4D);
        long address = u32(data, r + 0x51);

        Element table = doc.createElement("table");
        table.setAttribute("name", name);
        table.setAttribute("category", "Scalars//" + category);
        table.setAttribute("storagetype", storageType);
        table.setAttribute("storageaddress", "0x" + Long.toHexString(address));
        table.setAttribute("endian", "big");
        table.setAttribute("sizey", "1");
        table.setAttribute("type", "1D");
        table.appendChild(createScaling(unit, scalar, offset));
        romNode.appendChild(table);
    }

    /*
     * How the diagnostics are stored depends on the PCM. The header names the layout, older
     * definitions leave it 0 and the JET tuner picks it by the definition name. A and B are the
     * two addresses of the record, the mask selects the bit of the DTC where DTCs share a byte.
     *   1: enabled = bit at A, type = byte at B
     *   2: byte at B, type X means disabled
     *   3: enabled = bit at A, type = bits at B, A + 2(B-A) and A + 3(B-A)
     *   4: enabled = bit at A + (A-B)/2, type = bits at A, B and B + (A-B)/2
     *   5, 6: byte at A = B, bit 2 enabled, bits 0-1 type
     */
    private static int dtcMode(byte[] data, String fileName) {
        int mode = u16(data, OFFSET_DTC_MODE);
        if (mode != 0) {
            return mode;
        }
        String name = (fileName + " " + new String(data, OFFSET_NAME, 0xF)).toUpperCase();
        if (name.contains("JET_07") || name.contains("OBD2_07")) {
            return DTC_MODE_SINGLE_BYTE;
        }
        if (name.contains("JET_08") || name.contains("OBD2_08")) {
            return DTC_MODE_FOUR_ARRAYS;
        }
        if (name.contains("JET_29") || name.contains("OBD2_29")) {
            return DTC_MODE_SPLIT_ARRAYS;
        }
        return DTC_MODE_ENABLE_AND_TYPE;
    }

    private static final String TYPE_A = "MIL on 1st Error (Type A)";
    private static final String TYPE_B = "MIL on 2nd Error (Type B)";
    private static final String TYPE_C = "No MIL (Type C)";
    private static final String TYPE_X = "No Error Reporting (Type X)";

    private void parseDTC(int r, String category) {
        String name = text(r + 4, 0x32);
        if (name.isEmpty()) {
            return;
        }

        // Put the P-Code in front so the DTCs are sorted by it
        Matcher matcher = DTC_CODE.matcher(name);
        if (matcher.find()) {
            name = (matcher.group(1) + " " + name.replace(matcher.group(1), "")).trim();
        }
        category = "DTC//" + category;

        long a = u32(data, r + 0x36);
        int mask = data[r + 0x3A] & 0xFF;
        long b = u32(data, r + 0x3C);
        long half = (a - b) / 2;

        switch (dtcMode) {
        case DTC_MODE_SINGLE_BYTE:
            romNode.appendChild(createStates(name, category, b, 0xFF,
                    TYPE_A, TYPE_B, "SVS on Error (Type C)", "No MIL (Type D)", TYPE_X));
            break;
        case DTC_MODE_FOUR_ARRAYS:
            // (MIL, 2nd) = 10 Type A, 11 Type B, 01 Type C (SVS), 00 Type D (no MIL)
            romNode.appendChild(createBitSwitch(name + " - Enabled", category, a, mask));
            romNode.appendChild(createBitSwitch(name + " - MIL", category, b, mask));
            romNode.appendChild(createBitSwitch(name + " - 2nd Error / SVS", category, a + 2 * (b - a), mask));
            romNode.appendChild(createBitSwitch(name + " - No Reporting", category, a + 3 * (b - a), mask));
            break;
        case DTC_MODE_SPLIT_ARRAYS:
            // No Reporting set: Type X, otherwise MIL set: Type A or B (2nd Error), MIL clear: Type C
            romNode.appendChild(createBitSwitch(name + " - Enabled", category, a + half, mask));
            romNode.appendChild(createBitSwitch(name + " - No Reporting", category, a, mask));
            romNode.appendChild(createBitSwitch(name + " - MIL", category, b, mask));
            romNode.appendChild(createBitSwitch(name + " - MIL on 2nd Error", category, b + half, mask));
            break;
        case DTC_MODE_BYTE_5:
        case DTC_MODE_BYTE_6:
            romNode.appendChild(createStates(name, category, b, 0x03, TYPE_X, TYPE_A, TYPE_B, TYPE_C));
            romNode.appendChild(createBitSwitch(name + " - Enabled", category, b, 0x04));
            break;
        default:
            romNode.appendChild(createStates(name, category, b, 0xFF, TYPE_A, TYPE_B, TYPE_C, TYPE_X));
            romNode.appendChild(createBitSwitch(name + " - Enabled", category, a, mask));
        }
    }

    // A switch whose value selects one of the states, in order starting at 0
    private Element createStates(String name, String category, long address, int mask, String... states) {
        Element table = createSingleByte(name, category, address);
        if (mask != 0xFF) {
            table.setAttribute("mask", Integer.toHexString(mask).toUpperCase());
        }
        for (int i = 0; i < states.length; i++) {
            table.appendChild(createState(states[i], i));
        }
        return table;
    }

    private static String tableStorageType(int type) {
        switch (type) {
        case TYPE_TABLE_UINT8:
            return "uint8";
        case TYPE_TABLE_INT8:
            return "int8";
        case TYPE_TABLE_UINT16:
            return "uint16";
        case TYPE_TABLE_INT16:
            return "int16";
        case TYPE_TABLE_UINT32:
            return "uint32";
        default:
            return "float";
        }
    }

    private static int elementSize(String storageType) {
        if (storageType.endsWith("8")) {
            return 1;
        }
        return storageType.endsWith("16") ? 2 : 4;
    }

    private void parseTable(int r, int type, String category) {
        String name = text(r + 0x40, 0x3C);
        if (name.isEmpty()) {
            return;
        }

        String nameAxis1 = text(r + 0x7C, 0x28);
        String nameAxis2 = text(r + 0xA4, 0x12);
        String storageType = tableStorageType(type);

        long address = u32(data, r + 6);
        int sizeX = u16(data, r + 0xA);
        int sizeY = u16(data, r + 0xC);
        float scalar = f32(data, r + 0x12);
        float offset = f32(data, r + 0x16);
        boolean swapXY = data[r + 0x3E] != 0;
        int axisRefX = u16(data, r + 0xB8);
        int axisRefY = u16(data, r + 0xBA);
        // The gap between the rows is stored in bytes
        int skipCells = u16(data, r + 0xC8) / elementSize(storageType);

        Element table = doc.createElement("table");
        table.setAttribute("name", name);
        table.setAttribute("category", category);
        table.setAttribute("storagetype", storageType);
        table.setAttribute("storageaddress", "0x" + Long.toHexString(address));
        table.setAttribute("endian", "big");
        table.setAttribute("swapxy", swapXY ? "true" : "false");

        boolean is2DTable = sizeY == 1 || sizeX == 1;
        int size2D = Math.max(sizeX, sizeY);

        if (is2DTable) {
            table.setAttribute("sizey", Integer.toString(size2D));
            table.setAttribute("type", "2D");
        } else {
            table.setAttribute("sizey", Integer.toString(sizeY));
            table.setAttribute("sizex", Integer.toString(sizeX));
            table.setAttribute("type", "3D");
            if (skipCells > 0) {
                table.setAttribute("skipCells", Integer.toString(skipCells));
            }
        }

        table.appendChild(createScaling(is2DTable ? (sizeX == 1 ? nameAxis1 : nameAxis2) : "", scalar, offset));

        if (!is2DTable) {
            Element tableX = doc.createElement("table");
            tableX.setAttribute("name", nameAxis1);
            tableX.setAttribute("sizex", Integer.toString(sizeX));
            tableX.setAttribute("type", "Static X Axis");
            fillAxisData(tableX, sizeX, axisRefX);
            table.appendChild(tableX);
        }

        int sizeAxisY = is2DTable ? size2D : sizeY;
        Element tableY = doc.createElement("table");
        tableY.setAttribute("name", nameAxis2);
        tableY.setAttribute("sizey", Integer.toString(sizeAxisY));
        tableY.setAttribute("type", "Static Y Axis");
        fillAxisData(tableY, sizeAxisY, axisRefY);
        table.appendChild(tableY);

        romNode.appendChild(table);
    }

    // The axis labels are a comma separated list in the .tff file, referenced starting at 1
    private void fillAxisData(Element axis, int size, int axisRef) {
        String[] labels = new String[0];
        if (axisRef > 0 && axisRef <= axisLabels.size()) {
            labels = axisLabels.get(axisRef - 1).split(",");
        }

        for (int i = 0; i < size; i++) {
            Element value = doc.createElement("data");
            value.setTextContent(i < labels.length ? labels[i].trim() : " ");
            axis.appendChild(value);
        }
    }

    private Element createScaling(String units, float scalar, float offset) {
        Element scaling = doc.createElement("scaling");
        scaling.setAttribute("expression", constructExpression(scalar, offset));
        scaling.setAttribute("units", units);
        scaling.setAttribute("format", "0.##");
        return scaling;
    }

    private static String constructExpression(float scalar, float offset) {
        String scalarString = (scalar > 0.99 && scalar < 1.01) ? "" : (" * " + scalar);
        String offsetString = offset == 0.0 ? "" : (" + " + offset);
        return "x" + scalarString + offsetString;
    }

    private String text(int offset, int length) {
        return new String(data, offset, length).trim();
    }

    private static int u16(byte[] data, int offset) {
        return ByteBuffer.wrap(data, offset, 2).order(ByteOrder.LITTLE_ENDIAN).getShort() & 0xFFFF;
    }

    private static long u32(byte[] data, int offset) {
        return ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).getInt() & 0xFFFFFFFFL;
    }

    private static float f32(byte[] data, int offset) {
        return ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
    }
}
