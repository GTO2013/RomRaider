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

import java.beans.PropertyVetoException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Vector;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.swing.JInternalFrame;
import javax.swing.SwingUtilities;

import com.eclipsesource.json.Json;
import com.eclipsesource.json.JsonArray;
import com.eclipsesource.json.JsonObject;
import com.eclipsesource.json.JsonValue;
import com.romraider.editor.ecu.ECUEditor;
import com.romraider.editor.ecu.ECUEditorManager;
import com.romraider.editor.ecu.OpenImageWorker;
import com.romraider.maps.DataCell;
import com.romraider.maps.PresetManager;
import com.romraider.maps.PresetManager.PresetEntry;
import com.romraider.maps.Rom;
import com.romraider.maps.Scale;
import com.romraider.maps.Table;
import com.romraider.maps.Table1D;
import com.romraider.maps.Table2D;
import com.romraider.maps.Table3D;
import com.romraider.maps.UserLevelException;
import com.romraider.swing.TableFrame;
import com.romraider.swing.TableTreeNode;
import com.romraider.util.HexUtil;
import com.romraider.util.JEPUtil;
import com.romraider.util.NumberUtil;

// The tools an MCP client can call. They use the editor's own functions on the Swing thread.
final class McpTools {
    private static final int MAX_LISTED = 500;
    private static final long OPEN_TIMEOUT_MS = 120000;
    private static final MathContext PRECISION = new MathContext(12);

    private static final String ROM = "File name or index from roms_list. Defaults to the ROM selected in the editor.";
    private static final String TABLE = "Table name as shown in the editor tree";
    private static final String RAW = "Stored (bin) values instead of converted ones";

    private McpTools() {
    }

    static JsonArray list() {
        JsonArray tools = new JsonArray()
                .add(tool("roms_list", "List the ROM images open in the editor, with their definition, "
                        + "modified tables and whether they differ from their file."))
                .add(tool("rom_open", "Open a ROM image in the editor and wait until it is loaded. The definition "
                        + "is matched like File > Open; a dialog the editor shows has to be answered there.",
                        "path!", "string", "Absolute path of the image file"))
                .add(tool("rom_save", "Write the image to its file, or to path. Checksums are updated like File > Save.",
                        "rom", "string", ROM,
                        "path", "string", "Target file, defaults to the ROM's own file",
                        "overwrite", "boolean", "Allow replacing a different existing file"))
                .add(tool("rom_close", "Close a ROM and its table frames. Refuses when the image differs from "
                        + "its file unless discard is true.",
                        "rom", "string", ROM,
                        "discard", "boolean", "Close even with unsaved changes"))
                .add(tool("tables_list", "List tables of a ROM with type, category and address.",
                        "rom", "string", ROM,
                        "filter", "string", "Only names containing this text",
                        "category", "string", "Only this category or its subcategories",
                        "modified_only", "boolean", "Only tables changed since load"))
                .add(tool("table_read", "Read a table's converted values with its axes, units and, for switches, "
                        + "states. 3D values are rows: values[y][x].",
                        "rom", "string", ROM,
                        "table!", "string", TABLE,
                        "raw", "boolean", RAW))
                .add(tool("table_write", "Write cell values and return the table as stored. Pass values "
                        + "(laid out as table_read returns them, null keeps a cell) or cells.",
                        "rom", "string", ROM,
                        "table!", "string", TABLE,
                        "axis", "string", "Write the cells of the 'x' or 'y' axis instead of the data",
                        "values", "array", "All values of the table or axis",
                        "cells", "array", "Individual cells: [{x, y, value}], tables with one dimension use x",
                        "raw", "boolean", RAW))
                .add(tool("table_modified", "Cells that differ from load, with original and current converted values.",
                        "rom", "string", ROM,
                        "table!", "string", TABLE))
                .add(tool("table_switch", "Set a switch table to one of its states (see table_read).",
                        "rom", "string", ROM,
                        "table!", "string", TABLE,
                        "state!", "string", "State name"))
                .add(tool("table_open", "Open a table in the editor, or bring its frame to the front.",
                        "rom", "string", ROM,
                        "table!", "string", TABLE))
                .add(tool("editor_selection", "What the user has selected in the editor: the selected ROM, "
                        + "the active table frame and its selected cells."));
        EmulatorTools.list(tools);
        return tools;
    }

    // params are triples of name, JSON type and description; a name ending in ! is required
    static JsonObject tool(String name, String description, String... params) {
        JsonObject properties = new JsonObject();
        JsonArray required = new JsonArray();
        for (int i = 0; i < params.length; i += 3) {
            String param = params[i];
            if (param.endsWith("!")) {
                param = param.substring(0, param.length() - 1);
                required.add(param);
            }
            properties.add(param, new JsonObject().add("type", params[i + 1]).add("description", params[i + 2]));
        }
        JsonObject schema = new JsonObject().add("type", "object").add("properties", properties);
        if (!required.isEmpty()) schema.add("required", required);
        return new JsonObject().add("name", name).add("description", description).add("inputSchema", schema);
    }

    // Failures the client can act on are IllegalArgumentExceptions
    static JsonObject call(final String name, final JsonObject args) throws Exception {
        if ("rom_open".equals(name)) return openRom(args);

        return onSwingThread(new Callable<JsonObject>() {
            @Override
            public JsonObject call() throws Exception {
                if ("roms_list".equals(name)) return listRoms();
                if ("rom_save".equals(name)) return saveRom(rom(args), args);
                if ("rom_close".equals(name)) return closeRom(rom(args), args);
                if ("tables_list".equals(name)) return listTables(rom(args), args);
                if ("table_read".equals(name)) return read(table(args), args.getBoolean("raw", false));
                if ("table_write".equals(name)) return write(table(args), args);
                if ("table_modified".equals(name)) return modified(table(args));
                if ("table_switch".equals(name)) return setSwitch(table(args), string(args, "state"));
                if ("table_open".equals(name)) {
                    Table table = table(args);
                    reveal(table, null);
                    return new JsonObject().add("opened", table.getName());
                }
                if ("editor_selection".equals(name)) return selection();
                JsonObject emulator = EmulatorTools.call(name, args);
                if (emulator != null) return emulator;
                throw new IllegalArgumentException("Unknown tool: " + name);
            }
        });
    }

    // The rom model and its views are not thread safe
    private static <T> T onSwingThread(final Callable<T> task) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) return task.call();

        final List<T> result = new ArrayList<T>();
        final List<Exception> failure = new ArrayList<Exception>();
        SwingUtilities.invokeAndWait(new Runnable() {
            @Override
            public void run() {
                try {
                    result.add(task.call());
                } catch (Exception e) {
                    failure.add(e);
                }
            }
        });
        if (!failure.isEmpty()) throw failure.get(0);
        return result.get(0);
    }

    private static String string(JsonObject args, String name) {
        JsonValue value = args.get(name);
        if (value == null || !value.isString()) throw new IllegalArgumentException("Pass '" + name + "' as a string");
        return value.asString();
    }

    private static Rom rom(JsonObject args) {
        ECUEditor editor = ECUEditorManager.getECUEditor();
        Vector<Rom> roms = editor.getImages();
        JsonValue ref = args.get("rom");
        if (ref == null || ref.isNull()) {
            if (editor.getLastSelectedRom() != null) return editor.getLastSelectedRom();
            if (roms.size() == 1) return roms.get(0);
            throw new IllegalArgumentException(roms.isEmpty() ? "No ROM is open" : "Several ROMs are open, pass 'rom'");
        }

        String name = ref.isString() ? ref.asString() : ref.toString();
        for (int i = 0; i < roms.size(); i++) {
            Rom rom = roms.get(i);
            if (name.equals(String.valueOf(i)) || name.equalsIgnoreCase(rom.getFileName())
                    || name.equalsIgnoreCase(rom.getFullFileName().getAbsolutePath())) {
                return rom;
            }
        }
        throw new IllegalArgumentException("No open ROM matches '" + name + "'");
    }

    private static Table table(JsonObject args) {
        Rom rom = rom(args);
        String name = string(args, "table");
        Table table = rom.getTableByName(name);
        if (table == null) {
            throw new IllegalArgumentException("No table '" + name + "' in " + rom.getFileName() + ", see tables_list");
        }
        return table;
    }

    private static JsonObject listRoms() throws IOException {
        ECUEditor editor = ECUEditorManager.getECUEditor();
        JsonArray roms = new JsonArray();
        Vector<Rom> images = editor.getImages();
        for (int i = 0; i < images.size(); i++) {
            roms.add(describe(images.get(i)).add("index", i)
                    .add("selected", images.get(i) == editor.getLastSelectedRom()));
        }
        return new JsonObject().add("roms", roms);
    }

    private static JsonObject describe(Rom rom) throws IOException {
        JsonArray modified = new JsonArray();
        for (Table table : rom.getTables()) {
            if (isModified(table)) modified.add(table.getName());
        }
        File file = rom.getFullFileName();
        return new JsonObject()
                .add("file", rom.getFileName())
                .add("path", file.getAbsolutePath())
                .add("xmlid", rom.getRomIDString())
                .add("definition", rom.getDefinitionPath() == null ? null : rom.getDefinitionPath().getAbsolutePath())
                .add("tables", rom.getTables().size())
                .add("modified_tables", modified)
                .add("unsaved", !file.isFile() || !Arrays.equals(ECUEditor.readFile(file), rom.getBinary()));
    }

    private static JsonObject openRom(JsonObject args) throws Exception {
        File file = new File(string(args, "path"));
        if (!file.isFile()) throw new IllegalArgumentException("No such file: " + file.getAbsolutePath());

        final ECUEditor editor = ECUEditorManager.getECUEditor();
        final Vector<Rom> before = editor.getImages();
        OpenImageWorker worker = new OpenImageWorker(file);
        worker.addPropertyChangeListener(editor.getStatusPanel());
        worker.execute();
        try {
            worker.get(OPEN_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IllegalArgumentException("Opening the ROM timed out, a dialog may be waiting in the editor");
        }

        // The editor adds the ROM on the Swing thread shortly after the worker has finished
        for (int i = 0; i < 100; i++) {
            JsonObject opened = onSwingThread(new Callable<JsonObject>() {
                @Override
                public JsonObject call() throws IOException {
                    for (Rom rom : editor.getImages()) {
                        if (!before.contains(rom)) return describe(rom);
                    }
                    return null;
                }
            });
            if (opened != null) return opened;
            Thread.sleep(50);
        }
        throw new IllegalArgumentException("The ROM was not opened, the editor has shown why");
    }

    private static JsonObject saveRom(Rom rom, JsonObject args) throws IOException {
        File target = args.get("path") == null ? rom.getFullFileName() : new File(string(args, "path"));
        boolean isOwnFile = target.getAbsoluteFile().equals(rom.getFullFileName().getAbsoluteFile());
        if (target.exists() && !isOwnFile && !args.getBoolean("overwrite", false)) {
            throw new IllegalArgumentException(target.getAbsolutePath() + " exists, pass overwrite to replace it");
        }

        FileOutputStream out = new FileOutputStream(target);
        try {
            out.write(rom.saveFile());
        } finally {
            out.close();
        }
        rom.setFullFileName(target.getAbsoluteFile());
        return new JsonObject().add("saved", target.getAbsolutePath());
    }

    private static JsonObject closeRom(Rom rom, JsonObject args) throws IOException {
        if (describe(rom).get("unsaved").asBoolean() && !args.getBoolean("discard", false)) {
            throw new IllegalArgumentException(rom.getFileName() + " has unsaved changes, save it or pass discard");
        }
        String name = rom.getFileName();
        ECUEditor editor = ECUEditorManager.getECUEditor();
        editor.setLastSelectedRom(rom);
        editor.closeImage();
        return new JsonObject().add("closed", name);
    }

    private static JsonObject listTables(Rom rom, JsonObject args) {
        String filter = args.getString("filter", "").toLowerCase();
        String category = args.getString("category", "").toLowerCase();
        boolean isModifiedOnly = args.getBoolean("modified_only", false);

        JsonArray tables = new JsonArray();
        int matches = 0;
        for (Table table : rom.getTables()) {
            if (!table.getName().toLowerCase().contains(filter)) continue;
            if (!table.getCategory().toLowerCase().startsWith(category)) continue;
            if (isModifiedOnly && !isModified(table)) continue;
            if (matches++ < MAX_LISTED) tables.add(summary(table));
        }
        JsonObject result = new JsonObject().add("count", matches).add("tables", tables);
        if (matches > MAX_LISTED) result.add("truncated", true);
        return result;
    }

    private static JsonObject summary(Table table) {
        int dimension = table.getType().getDimension();
        JsonObject summary = new JsonObject()
                .add("name", table.getName())
                .add("type", dimension > 0 ? dimension + "D" : "Switch")
                .add("category", table.getCategory());
        if (!table.isStaticDataTable()) summary.add("address", HexUtil.intToHexString(table.getStorageAddress()));
        if (isModified(table)) summary.add("modified", true);
        return summary;
    }

    static JsonObject read(Table table, boolean isRaw) {
        JsonObject json = summary(table);
        if (table.getCurrentScale() != null) json.add("units", table.getCurrentScale().getUnit());
        if (table.isLocked()) json.add("locked", true);

        if (table instanceof Table3D) {
            Table3D t3 = (Table3D) table;
            json.add("x_axis", axis(t3.getXAxis(), isRaw));
            json.add("y_axis", axis(t3.getYAxis(), isRaw));
            DataCell[][] data = t3.get3dData();
            JsonArray rows = new JsonArray();
            for (int y = 0; y < t3.getSizeY(); y++) {
                JsonArray row = new JsonArray();
                for (int x = 0; x < t3.getSizeX(); x++) {
                    row.add(value(data[x][y], isRaw));
                }
                rows.add(row);
            }
            json.add("values", rows);
        } else {
            if (table instanceof Table2D) json.add("axis", axis(((Table2D) table).getAxis(), isRaw));
            json.add("values", values(table, isRaw));
        }

        PresetManager presets = table.getPresetManager();
        if (presets != null && !presets.getPresets().isEmpty()) {
            JsonArray states = new JsonArray();
            for (PresetEntry entry : presets.getPresets()) {
                states.add(new JsonObject().add("name", entry.getName()).add("active", presets.isPresetActive(entry)));
            }
            json.add("states", states);
        }
        return json;
    }

    private static JsonObject axis(Table1D axis, boolean isRaw) {
        JsonObject json = new JsonObject().add("name", axis.getName() == null ? "" : axis.getName());
        if (axis.getCurrentScale() != null) json.add("units", axis.getCurrentScale().getUnit());
        return json.add("values", values(axis, isRaw));
    }

    private static JsonArray values(Table table, boolean isRaw) {
        JsonArray values = new JsonArray();
        for (DataCell cell : table.getData()) {
            values.add(value(cell, isRaw));
        }
        return values;
    }

    static JsonValue value(DataCell cell, boolean isRaw) {
        if (cell.getStaticText() != null) return Json.value(cell.getStaticText());
        return number(isRaw ? cell.getBinValue() : cell.getRealValue());
    }

    // Trims binary floating point noise like 0.30000000000000004
    private static JsonValue number(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return Json.value(String.valueOf(value));
        return Json.value(new BigDecimal(value).round(PRECISION).doubleValue());
    }

    static JsonObject write(Table table, JsonObject args) {
        Table target = table;
        String axis = args.getString("axis", "data");
        if (table instanceof Table3D && axis.equalsIgnoreCase("x")) target = ((Table3D) table).getXAxis();
        else if (table instanceof Table3D && axis.equalsIgnoreCase("y")) target = ((Table3D) table).getYAxis();
        else if (table instanceof Table2D && !axis.equalsIgnoreCase("data")) target = ((Table2D) table).getAxis();
        else if (!axis.equalsIgnoreCase("data")) throw new IllegalArgumentException(table.getName() + " has no axis");

        boolean isRaw = args.getBoolean("raw", false);
        List<DataCell> changed = new ArrayList<DataCell>();
        try {
            JsonValue values = args.get("values");
            if (values != null && target instanceof Table3D) {
                Table3D t3 = (Table3D) target;
                for (int y = 0; y < t3.getSizeY(); y++) {
                    for (int x = 0; x < t3.getSizeX(); x++) {
                        set(cell(target, x, y), values.asArray().get(y).asArray().get(x), isRaw, changed);
                    }
                }
            } else if (values != null) {
                for (int i = 0; i < target.getDataSize(); i++) {
                    set(cell(target, i, 0), values.asArray().get(i), isRaw, changed);
                }
            }
            JsonValue cells = args.get("cells");
            if (cells != null) {
                for (JsonValue entry : cells.asArray()) {
                    JsonObject cell = entry.asObject();
                    set(cell(target, cell.getInt("x", 0), cell.getInt("y", 0)), cell.get("value"), isRaw, changed);
                }
            }
            if (values == null && cells == null) throw new IllegalArgumentException("Pass values or cells");
        } catch (UserLevelException e) {
            throw new IllegalArgumentException("The table's user level " + e.getLevel()
                    + " is above the editor's user level");
        } catch (IndexOutOfBoundsException e) {
            throw new IllegalArgumentException("The values do not fit the size of " + table.getName());
        } catch (UnsupportedOperationException e) {
            throw new IllegalArgumentException("Pass numbers, 3D values as rows: " + e.getMessage());
        }

        reveal(table, changed);
        return read(table, isRaw).add("changed_cells", changed.size());
    }

    private static DataCell cell(Table target, int x, int y) {
        return target instanceof Table3D ? ((Table3D) target).get3dData()[x][y] : target.getData()[x];
    }

    private static void set(DataCell cell, JsonValue value, boolean isRaw, List<DataCell> changed)
            throws UserLevelException {
        if (value == null || value.isNull()) return;
        if (cell.getStaticText() != null) throw new IllegalArgumentException("Static axis cells cannot be written");

        double before = cell.getBinValue();
        if (isRaw || cell.getTable().getCurrentScale() == null) {
            cell.setBinValue(value.asDouble());
        } else {
            cell.setRealValue(NumberUtil.stringValue(value.asDouble()));
        }
        if (cell.getBinValue() != before) changed.add(cell);
    }

    private static List<DataCell> cells(Table table) {
        List<DataCell> cells = new ArrayList<DataCell>();
        if (table instanceof Table3D) {
            Table3D t3 = (Table3D) table;
            cells.addAll(Arrays.asList(t3.getXAxis().getData()));
            cells.addAll(Arrays.asList(t3.getYAxis().getData()));
            for (DataCell[] column : t3.get3dData()) {
                cells.addAll(Arrays.asList(column));
            }
        } else {
            if (table instanceof Table2D) cells.addAll(Arrays.asList(((Table2D) table).getAxis().getData()));
            cells.addAll(Arrays.asList(table.getData()));
        }
        return cells;
    }

    private static boolean isModified(DataCell cell) {
        return cell.getStaticText() == null && cell.getBinValue() != cell.getOriginalValue();
    }

    private static boolean isModified(Table table) {
        for (DataCell cell : cells(table)) {
            if (isModified(cell)) return true;
        }
        return false;
    }

    // Column and row of a cell, or its index for tables with one dimension, and the axis it is on
    private static JsonObject position(Table table, DataCell cell) {
        JsonObject position = new JsonObject();
        Table owner = cell.getTable();
        if (owner != table) {
            position.add("axis", table instanceof Table3D && ((Table3D) table).getYAxis() == owner ? "y" : "x");
        }
        if (owner instanceof Table3D) {
            DataCell[][] data = ((Table3D) owner).get3dData();
            for (int x = 0; x < data.length; x++) {
                int y = Arrays.asList(data[x]).indexOf(cell);
                if (y >= 0) return position.add("x", x).add("y", y);
            }
        }
        return position.add("x", Arrays.asList(owner.getData()).indexOf(cell));
    }

    static JsonObject modified(Table table) {
        JsonArray cells = new JsonArray();
        int count = 0;
        for (DataCell cell : cells(table)) {
            if (!isModified(cell) || count++ >= MAX_LISTED) continue;
            Scale scale = cell.getTable().getCurrentScale();
            double original = cell.getOriginalValue();
            cells.add(position(table, cell)
                    .add("original", number(scale == null ? original : JEPUtil.evaluate(scale.getExpression(), original)))
                    .add("current", number(cell.getRealValue())));
        }
        return new JsonObject().add("table", table.getName()).add("count", count).add("cells", cells);
    }

    private static JsonObject setSwitch(Table table, String state) {
        PresetManager presets = table.getPresetManager();
        if (presets != null) {
            for (PresetEntry entry : presets.getPresets()) {
                if (entry.getName().equalsIgnoreCase(state)) {
                    presets.applyPreset(entry);
                    reveal(table, null);
                    return read(table, true);
                }
            }
        }
        throw new IllegalArgumentException(table.getName() + " has no state '" + state + "'");
    }

    private static JsonObject selection() {
        ECUEditor editor = ECUEditorManager.getECUEditor();
        JsonObject result = new JsonObject();
        if (editor.getLastSelectedRom() != null) result.add("rom", editor.getLastSelectedRom().getFileName());

        JInternalFrame frame = editor.getRightPanel().getSelectedFrame();
        if (!(frame instanceof TableFrame) || ((TableFrame) frame).getTable() == null) return result;

        Table table = ((TableFrame) frame).getTable();
        JsonArray selected = new JsonArray();
        for (DataCell cell : cells(table)) {
            if (cell.isSelected()) selected.add(position(table, cell).add("value", value(cell, false)));
        }
        return result.add("table", table.getName()).add("selected_cells", selected);
    }

    // Opens the table's frame or brings it to the front, and selects the changed cells
    private static void reveal(Table table, List<DataCell> changed) {
        ECUEditor editor = ECUEditorManager.getECUEditorWithoutCreation();
        TableTreeNode node = table.getRom().getTableNodeByName(table.getName());
        if (editor == null || node == null) return;

        TableFrame frame = table.getTableFrame();
        if (frame == null || frame.isClosed() || frame.getParent() == null) {
            table.setTableFrame(null);
            editor.displayTable(node);
            frame = table.getTableFrame();
        }
        if (frame != null) {
            try {
                frame.setIcon(false);
                frame.setSelected(true);
            } catch (PropertyVetoException e) {
                // The frame stays where it is
            }
            frame.toFront();
        }

        if (changed != null && !changed.isEmpty()) {
            table.clearSelection();
            for (DataCell cell : changed) {
                cell.setSelected(true);
            }
        }
        table.colorCells();
    }
}
