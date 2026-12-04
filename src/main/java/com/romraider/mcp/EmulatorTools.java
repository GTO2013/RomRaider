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

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import com.eclipsesource.json.JsonArray;
import com.eclipsesource.json.JsonObject;
import com.romraider.emulator.EmulatorController;
import com.romraider.emulator.EmulatorSession;
import com.romraider.emulator.HitMap;

// The ROM emulator connected in the editor (Emulator menu). Edits reach it by themselves while Live Updates is on.
final class EmulatorTools {
    private EmulatorTools() {
    }

    static void list(JsonArray tools) {
        tools.add(McpTools.tool("emulator_status", "State of the ROM emulator connected in the editor: device, "
                + "linked image, whether edits go out live, the address hit trace and its hit rate."))
            .add(McpTools.tool("emulator_set", "Switch the options of the Emulator menu and return the new state.",
                "live", "boolean", "Live Updates: send edits to the ECU as they are made, checksums included",
                "trace", "boolean", "Address Hit Trace: trace the ECU's reads of the open tables, or of all "
                + "tables when none is open",
                "accumulate", "boolean", "Accumulate Hits: keep the hit marks instead of fading them",
                "clear_hits", "boolean", "Forget the hits counted so far"))
            .add(McpTools.tool("emulator_hits", "The cells the ECU read since the hits were cleared, most read "
                + "first. 3D cells give x/y with their axis values, others their index. The trace samples the "
                + "reads: counts show where the engine runs, not exact read counts.",
                "table", "string", "Only this table",
                "limit", "integer", "Number of cells, default 50"));
    }

    // Null if name is not an emulator tool
    static JsonObject call(String name, JsonObject args) throws Exception {
        EmulatorController c = EmulatorController.getInstance();
        if ("emulator_status".equals(name)) return status();
        if ("emulator_set".equals(name)) {
            if (args.get("live") != null) c.setLive(args.getBoolean("live", true));
            if (args.get("trace") != null) c.setTrace(args.getBoolean("trace", false));
            if (args.get("accumulate") != null) c.setAccumulate(args.getBoolean("accumulate", false));
            if (args.getBoolean("clear_hits", false)) c.clearHits();
            return status();
        }
        if ("emulator_hits".equals(name)) return hits(args.getString("table", null), args.getInt("limit", 50));
        return null;
    }

    private static JsonObject hits(String only, int limit) {
        EmulatorSession s = EmulatorController.getInstance().getSession();
        if (s == null) throw new IllegalArgumentException("No emulator is linked to an image (Emulator > Connect)");

        List<Map.Entry<HitMap.Target, Integer>> hits = new ArrayList<Map.Entry<HitMap.Target, Integer>>();
        for (Map.Entry<HitMap.Target, Integer> e : s.getHitCounts().entrySet()) {
            if (only == null || only.equalsIgnoreCase(e.getKey().table.getName())) hits.add(e);
        }
        Collections.sort(hits, new Comparator<Map.Entry<HitMap.Target, Integer>>() {
            @Override
            public int compare(Map.Entry<HitMap.Target, Integer> a, Map.Entry<HitMap.Target, Integer> b) {
                return b.getValue() - a.getValue();
            }
        });

        JsonArray cells = new JsonArray();
        for (int i = 0; i < hits.size() && i < limit; i++) {
            HitMap.Target t = hits.get(i).getKey();
            JsonObject o = new JsonObject().add("table", t.table.getName());
            if (t.x >= 0) {
                o.add("x", t.x).add("y", t.y);
                if (t.xAxis != null) o.add("x_axis", McpTools.value(t.xAxis, false));
                if (t.yAxis != null) o.add("y_axis", McpTools.value(t.yAxis, false));
            } else {
                o.add("index", t.y);
                if (t.yAxis != null) o.add("axis", McpTools.value(t.yAxis, false));
            }
            cells.add(o.add("value", McpTools.value(t.cell, false)).add("hits", hits.get(i).getValue()));
        }
        return status().add("cells", cells);
    }

    private static JsonObject status() {
        EmulatorController c = EmulatorController.getInstance();
        JsonObject o = new JsonObject()
                .add("connected", c.isConnected())
                .add("busy", c.isBusy())
                .add("status", c.getStatusText())
                .add("live", c.isLive())
                .add("trace", c.isTrace())
                .add("accumulate", c.isAccumulate());
        if (c.isConnected()) {
            o.add("device", c.getDriver().getDescription()).add("port", c.getPort());
        }
        EmulatorSession s = c.getSession();
        if (s != null) {
            o.add("image", s.getRom().getFileName())
                    .add("bytes_sent", s.getBytesSent())
                    .add("hits_total", s.getHitTotal())
                    .add("hits_per_second", Math.round(c.getHitRate()));
            if (s.getTraceProblem() != null) o.add("trace_problem", s.getTraceProblem());
        }
        return o;
    }
}
