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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import com.eclipsesource.json.Json;
import com.eclipsesource.json.JsonArray;
import com.eclipsesource.json.JsonObject;
import com.eclipsesource.json.JsonValue;
import com.romraider.Settings;
import com.romraider.maps.DataCell;
import com.romraider.maps.PresetManager;
import com.romraider.maps.PresetManager.PresetEntry;
import com.romraider.maps.Rom;
import com.romraider.maps.Table;
import com.romraider.maps.Table1D;
import com.romraider.maps.Table2D;
import com.romraider.maps.Table3D;
import com.romraider.maps.TableSwitch;
import com.romraider.swing.TableFrame;
import com.romraider.swing.TableMenuBar;

/**
 * Tables compared between two open ROMs, or two tables of one ROM. A difference
 * is always other minus rom, so rom is the baseline.
 */
final class CompareTools {
    private static final int MAX_LISTED = 500;

    private CompareTools() {
    }

    static void register(ToolRegistry registry) {
        registry.add(new McpTool("table_compare", "Compare a table between two open ROMs. 'difference' is "
                + "other_rom minus rom, shaped like table_read values (3D as rows values[y][x]). Tables of "
                + "different sizes are compared at rom's axis values, looking other_rom's table up like the ECU.",
                Schema.withTable().otherRom()
                        .string("other_table", "Table name in other_rom, defaults to table", false)
                        .choice("align", "index: cell by cell, needs equal sizes. axis: other_rom's table "
                                + "interpolated at rom's axis values. auto (default): index when the sizes "
                                + "match, otherwise axis", false, "auto", "index", "axis")
                        .choice("mode", "Difference as absolute value (default) or percent of rom's value",
                                false, "absolute", "percent")
                        .bool("raw", "Compare stored (bin) values instead of converted ones, index alignment only")
                        .bool("include_values", "Also return both tables' values")
                        .bool("show", "Open other_rom's table in the editor, comparing against rom's")) {
            @Override
            JsonObject run(McpCall call) throws Exception {
                Rom rom = call.getRom();
                Rom other = call.getOtherRom(rom);
                Table table = call.getTable(rom);
                Table otherTable = McpCall.findTable(other, call.optString("other_table", table.getName()));
                if (table == otherTable) {
                    throw new McpException("Both sides are the same table, pass other_rom or other_table");
                }
                String align = call.optString("align", "auto");
                if (!Arrays.asList("auto", "index", "axis").contains(align)) {
                    throw new McpException("align must be auto, index or axis");
                }
                String mode = call.optString("mode", "absolute");
                if (!mode.equals("absolute") && !mode.equals("percent")) {
                    throw new McpException("mode must be absolute or percent");
                }
                boolean percent = mode.equals("percent");

                JsonObject result = compare(table, otherTable, align, percent, call.optBoolean("raw", false),
                        call.optBoolean("include_values", false), call);
                if (call.optBoolean("show", false)) show(call, table, otherTable, percent);
                return result;
            }
        });

        registry.add(new McpTool("roms_compare", "Tables that differ between two open ROMs, matched by name, "
                + "with their number of differing cells and largest converted difference (other_rom minus rom). "
                + "table_compare shows the cells of one table.",
                Schema.withRom().otherRom()
                        .string("filter", "Only names containing this text", false)
                        .string("category", "Only this category or its subcategories", false)
                        .integer("limit", "Most differing tables listed, default " + MAX_LISTED, false)) {
            @Override
            JsonObject run(McpCall call) throws Exception {
                Rom rom = call.getRom();
                Rom other = call.getOtherRom(rom);
                if (rom == other) throw new McpException("rom and other_rom are the same ROM");
                String filter = call.optString("filter", "").toLowerCase();
                String category = call.optString("category", null);
                int limit = call.optInt("limit", MAX_LISTED);

                JsonArray tables = new JsonArray();
                List<String> onlyInRom = new ArrayList<String>();
                List<String> onlyInOther = new ArrayList<String>();
                int compared = 0;
                int differing = 0;
                for (Table table : rom.getTables()) {
                    if (!matches(table, filter, category)) continue;
                    Table otherTable = other.getTableByName(table.getName());
                    if (otherTable == null) {
                        onlyInRom.add(table.getName());
                        continue;
                    }
                    compared++;
                    JsonObject difference = difference(table, otherTable);
                    if (difference != null && differing++ < limit) tables.add(difference);
                }
                for (Table otherTable : other.getTables()) {
                    if (matches(otherTable, filter, category) && rom.getTableByName(otherTable.getName()) == null) {
                        onlyInOther.add(otherTable.getName());
                    }
                }

                JsonObject result = new JsonObject()
                        .add("rom", rom.getFileName())
                        .add("other_rom", other.getFileName())
                        .add("tables_compared", compared)
                        .add("tables_identical", compared - differing)
                        .add("tables_different", differing)
                        .add("tables", tables);
                if (differing > limit) result.add("truncated", true);
                if (!onlyInRom.isEmpty()) result.add("only_in_rom", Js.strings(first(onlyInRom)));
                if (!onlyInOther.isEmpty()) result.add("only_in_other_rom", Js.strings(first(onlyInOther)));
                return result;
            }
        });
    }

    static JsonObject compare(Table table, Table other, String align, boolean percent, boolean raw,
            boolean includeValues, McpCall call) throws McpException {
        String type = TableJson.typeName(table);
        if (!type.equals(TableJson.typeName(other))) {
            throw new McpException(table.getName() + " is " + type + " in " + table.getRom().getFileName()
                    + " but " + TableJson.typeName(other) + " in " + other.getRom().getFileName());
        }

        JsonObject result = new JsonObject().add("table", table.getName());
        if (!other.getName().equals(table.getName())) result.add("other_table", other.getName());
        result.add("rom", table.getRom().getFileName())
                .add("other_rom", other.getRom().getFileName())
                .add("type", type);
        if (!raw && table.getCurrentScale() != null) {
            String units = table.getCurrentScale().getUnit();
            result.add("units", units);
            String otherUnits = other.getCurrentScale() == null ? null : other.getCurrentScale().getUnit();
            if (units != null && otherUnits != null && !units.equals(otherUnits)) {
                call.warn("Units differ: " + units + " in rom, " + otherUnits + " in other_rom");
            }
        }

        boolean sameSize = size(table).equals(size(other));
        if (align.equals("auto")) align = sameSize ? "index" : "axis";
        if (!sameSize) result.add("size", size(table)).add("other_size", size(other));
        List<Table1D> axes = axes(table);
        List<Table1D> otherAxes = axes(other);
        if (align.equals("index") && !sameSize) {
            throw new McpException("Sizes differ (" + size(table) + " and " + size(other)
                    + ")" + (axes.isEmpty() ? "" : ", use align axis"));
        }
        if (align.equals("axis")) {
            if (raw) throw new McpException("raw compares stored values cell by cell and needs align index");
            if (axes.isEmpty()) throw new McpException(type + " tables have no axis to align by");
            for (Table1D axis : concat(axes, otherAxes)) {
                if (axis.isStaticDataTable()) {
                    throw new McpException("Static axis " + axis.getName() + " has no values to align by");
                }
            }
        }
        result.add("align", align);

        String[] axisNames = table instanceof Table3D ? new String[] {"x_axis", "y_axis"} : new String[] {"axis"};
        boolean axesEqual = true;
        for (int i = 0; i < axes.size(); i++) {
            JsonArray values = TableJson.values(axes.get(i), raw);
            JsonArray otherValues = TableJson.values(otherAxes.get(i), raw);
            boolean equal = values.equals(otherValues);
            JsonObject axis = new JsonObject().add("name", axes.get(i).getName() == null ? "" : axes.get(i).getName())
                    .add("equal", equal).add("values", values);
            if (!equal) axis.add("other_values", otherValues);
            result.add(axisNames[i], axis);
            axesEqual &= equal;
        }
        if (!axesEqual && align.equals("index")) {
            call.warn("Axes differ, cells are compared by position. align axis compares at rom's axis values");
        }

        boolean grid = table instanceof Table3D;
        DataCell[][] rows = rows(table);
        DataCell[][] otherRows = align.equals("index") ? rows(other) : null;
        Stats stats = new Stats(percent);
        JsonArray difference = new JsonArray();
        JsonArray values = new JsonArray();
        JsonArray otherValues = new JsonArray();
        int outside = 0;
        for (int y = 0; y < rows.length; y++) {
            JsonArray differenceRow = new JsonArray();
            JsonArray valueRow = new JsonArray();
            JsonArray otherRow = new JsonArray();
            for (int x = 0; x < rows[y].length; x++) {
                JsonValue value = TableJson.value(rows[y][x], raw);
                JsonValue otherValue;
                if (otherRows != null) {
                    otherValue = TableJson.value(otherRows[y][x], raw);
                } else {
                    double queryX = axes.get(0).getData()[x].getRealValue();
                    Double queryY = grid ? axes.get(1).getData()[y].getRealValue() : null;
                    if (outside(otherAxes.get(0), queryX) || (grid && outside(otherAxes.get(1), queryY))) outside++;
                    otherValue = Js.num(other.queryTable(queryX, queryY));
                }
                JsonObject position = grid ? new JsonObject().add("x", x).add("y", y) : new JsonObject().add("x", x);
                differenceRow.add(stats.add(position, value, otherValue));
                valueRow.add(value);
                otherRow.add(otherValue);
            }
            difference.add(differenceRow);
            values.add(valueRow);
            otherValues.add(otherRow);
        }

        result.add("identical", sameSize && axesEqual && stats.different == 0)
                .add("cells_total", stats.total)
                .add("cells_different", stats.different);
        if (stats.different > 0) {
            if (stats.largest != null) result.add("max_difference", stats.largest);
            if (stats.numeric > 0) result.add("mean_difference", Js.num(stats.sum / stats.numeric));
            result.add("difference", grid ? difference : difference.get(0));
        }
        if (includeValues) {
            result.add("values", grid ? values : values.get(0))
                    .add("other_values", grid ? otherValues : otherValues.get(0));
        }
        if (outside > 0) {
            result.add("outside_other_axes", outside);
            call.warn(outside + " cells lie outside other_rom's axes, its edge values were used like the ECU does");
        }
        if (table instanceof TableSwitch) {
            result.add("state", Json.value(activeState(table))).add("other_state", Json.value(activeState(other)));
        }
        return result;
    }

    // One row of roms_compare, null when the tables hold the same values
    static JsonObject difference(Table table, Table other) {
        JsonObject summary = new JsonObject()
                .add("name", table.getName())
                .add("type", TableJson.typeName(table))
                .add("category", table.getCategory());
        if (!TableJson.typeName(table).equals(TableJson.typeName(other))) {
            return summary.add("other_type", TableJson.typeName(other));
        }
        if (!size(table).equals(size(other))) {
            return summary.add("size", size(table)).add("other_size", size(other));
        }

        DataCell[][] rows = rows(table);
        DataCell[][] otherRows = rows(other);
        int total = 0;
        int different = 0;
        double largest = 0;
        for (int y = 0; y < rows.length; y++) {
            for (int x = 0; x < rows[y].length; x++) {
                total++;
                DataCell cell = rows[y][x];
                DataCell otherCell = otherRows[y][x];
                if (same(cell, otherCell)) continue;
                different++;
                if (numeric(cell) && numeric(otherCell)) {
                    largest = Math.max(largest, Math.abs(otherCell.getRealValue() - cell.getRealValue()));
                }
            }
        }

        int axisCells = 0;
        List<Table1D> axes = axes(table);
        List<Table1D> otherAxes = axes(other);
        for (int i = 0; i < axes.size(); i++) {
            DataCell[] cells = axes.get(i).getData();
            DataCell[] otherCells = otherAxes.get(i).getData();
            for (int j = 0; j < cells.length; j++) {
                if (!same(cells[j], otherCells[j])) axisCells++;
            }
        }
        if (different == 0 && axisCells == 0) return null;

        summary.add("cells_different", different).add("cells_total", total);
        if (different > 0) summary.add("max_abs_difference", Js.num(largest));
        if (axisCells > 0) summary.add("axis_cells_different", axisCells);
        if (table instanceof TableSwitch) {
            summary.add("state", Json.value(activeState(table))).add("other_state", Json.value(activeState(other)));
        }
        return summary;
    }

    // other_rom's table opened in compare mode, so the frame shows other minus rom like the result
    private static void show(McpCall call, Table table, Table other, boolean percent) {
        McpView.reveal(other);
        TableFrame frame = other.getTableFrame();
        if (frame == null) {
            call.warn("other_rom's table could not be opened");
            return;
        }
        if (!size(table).equals(size(other))) {
            call.warn("The editor compares cell by cell, the sizes differ so the table opened without comparing");
            return;
        }
        TableMenuBar menu = frame.getTableMenuBar();
        other.setCompareValueType(Settings.DataType.BIN);
        menu.getCompareToBin().setSelected(true);
        (percent ? menu.getComparePercent() : menu.getCompareAbsolute()).setSelected(true);
        frame.getTableView().setCompareDisplay(percent ? Settings.CompareDisplay.PERCENT : Settings.CompareDisplay.ABSOLUTE);
        frame.compareByTable(table);
    }

    // Collects differences of numeric cells; text cells count as different when the text differs
    private static final class Stats {
        private final boolean percent;
        int total;
        int different;
        int numeric;
        double sum;
        double largestAbs = -1;
        JsonObject largest;

        Stats(boolean percent) {
            this.percent = percent;
        }

        JsonValue add(JsonObject position, JsonValue value, JsonValue otherValue) {
            total++;
            if (!value.isNumber() || !otherValue.isNumber()) {
                if (!value.equals(otherValue)) different++;
                return Json.NULL;
            }
            // Both are already rounded by Js.num, so float noise does not count as a difference
            double a = value.asDouble();
            double b = otherValue.asDouble();
            if (a != b) different++;
            double delta = a == b ? 0 : b - a;
            if (percent) {
                if (a == 0 && delta != 0) return Json.NULL;
                delta = a == 0 ? 0 : delta / Math.abs(a) * 100;
            }

            numeric++;
            sum += delta;
            if (delta != 0 && Math.abs(delta) > largestAbs) {
                largestAbs = Math.abs(delta);
                largest = position.add("value", value).add("other_value", otherValue).add("difference", Js.num(delta));
            }
            return Js.num(delta);
        }
    }

    private static boolean same(DataCell cell, DataCell other) {
        if (cell == null || other == null) return cell == other;
        if (cell.getStaticText() != null || other.getStaticText() != null) {
            return cell.getStaticText() != null && cell.getStaticText().equals(other.getStaticText());
        }
        if (cell.getBinValue() != other.getBinValue()) return false;
        if (sameScale(cell.getTable(), other.getTable())) return true;
        return Js.num(cell.getRealValue()).equals(Js.num(other.getRealValue()));
    }

    private static boolean sameScale(Table table, Table other) {
        if (table.getCurrentScale() == null || other.getCurrentScale() == null) {
            return table.getCurrentScale() == other.getCurrentScale();
        }
        return table.getCurrentScale().getExpression().equals(other.getCurrentScale().getExpression());
    }

    private static boolean numeric(DataCell cell) {
        return cell != null && cell.getStaticText() == null;
    }

    // Data cells as rows: one row for tables with one dimension, one per y axis cell for 3D
    private static DataCell[][] rows(Table table) {
        if (!(table instanceof Table3D)) return new DataCell[][] {table.getData()};
        Table3D t3 = (Table3D) table;
        DataCell[][] data = t3.get3dData();
        DataCell[][] rows = new DataCell[t3.getSizeY()][t3.getSizeX()];
        for (int y = 0; y < t3.getSizeY(); y++) {
            for (int x = 0; x < t3.getSizeX(); x++) {
                rows[y][x] = data[x][y];
            }
        }
        return rows;
    }

    private static List<Table1D> axes(Table table) {
        if (table instanceof Table3D) return Arrays.asList(((Table3D) table).getXAxis(), ((Table3D) table).getYAxis());
        if (table instanceof Table2D) return Collections.singletonList(((Table2D) table).getAxis());
        return Collections.emptyList();
    }

    // Data and axis sizes, so tables only match when every part does
    private static String size(Table table) {
        if (table instanceof Table3D) return ((Table3D) table).getSizeX() + "x" + ((Table3D) table).getSizeY();
        return String.valueOf(table.getDataSize());
    }

    private static boolean outside(Table1D axis, double value) {
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (DataCell cell : axis.getData()) {
            min = Math.min(min, cell.getRealValue());
            max = Math.max(max, cell.getRealValue());
        }
        return value < min || value > max;
    }

    private static String activeState(Table table) {
        PresetManager presets = table.getPresetManager();
        if (presets == null) return null;
        for (PresetEntry entry : presets.getPresets()) {
            if (presets.isPresetActive(entry)) return entry.getName();
        }
        return null;
    }

    private static boolean matches(Table table, String filter, String category) {
        if (!table.getName().toLowerCase().contains(filter)) return false;
        return category == null || table.getCategory().toLowerCase().startsWith(category.toLowerCase());
    }

    private static List<Table1D> concat(List<Table1D> a, List<Table1D> b) {
        List<Table1D> all = new ArrayList<Table1D>(a);
        all.addAll(b);
        return all;
    }

    private static List<String> first(List<String> names) {
        return names.size() > MAX_LISTED ? names.subList(0, MAX_LISTED) : names;
    }
}
