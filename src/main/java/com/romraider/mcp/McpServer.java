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

import static com.romraider.Version.PRODUCT_NAME;
import static com.romraider.Version.VERSION;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Arrays;
import java.util.List;

import org.apache.log4j.Logger;

import com.eclipsesource.json.Json;
import com.eclipsesource.json.JsonArray;
import com.eclipsesource.json.JsonObject;
import com.eclipsesource.json.JsonValue;
import com.eclipsesource.json.ParseException;
import com.eclipsesource.json.WriterConfig;
import com.romraider.Settings;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

/**
 * Model Context Protocol server (Streamable HTTP transport, JSON responses)
 * that lets an MCP client read and edit the ROMs open in the editor.
 * It listens on the loopback interface only and handles one request at a time.
 */
public final class McpServer implements HttpHandler {
    private static final Logger LOGGER = Logger.getLogger(McpServer.class);
    private static final McpServer INSTANCE = new McpServer();
    private static final List<String> PROTOCOLS = Arrays.asList("2025-06-18", "2025-03-26", "2024-11-05");
    private static final String INSTRUCTIONS =
            "Drives the running RomRaider editor. Every table you change is opened in the editor with the "
            + "changed cells selected, so the user sees each edit. Edits change the open image only, "
            + "rom_save writes the file.";

    private HttpServer server;
    private int port;

    private McpServer() {
    }

    public static McpServer getInstance() {
        return INSTANCE;
    }

    // Starts, stops or moves the server to match the settings
    public synchronized void applySettings(Settings settings) {
        int wanted = settings.isMcpEnabled() ? settings.getMcpPort() : 0;
        if (wanted == port) return;

        if (server != null) server.stop(0);
        server = null;
        port = 0;
        if (wanted == 0) return;

        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), wanted), 0);
            server.createContext("/mcp", this);
            server.start();
            port = wanted;
            LOGGER.info("MCP server listening on http://127.0.0.1:" + port + "/mcp");
        } catch (IOException e) {
            server = null;
            LOGGER.error("MCP server could not start on port " + wanted + ": " + e.getMessage());
        }
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try {
            String origin = exchange.getRequestHeaders().getFirst("Origin");
            if (origin != null && !isLocalOrigin(origin)) {
                send(exchange, 403, null);
            } else if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().add("Allow", "POST");
                send(exchange, 405, null);
            } else {
                JsonValue response;
                try {
                    response = handleMessage(Json.parse(readBody(exchange.getRequestBody())));
                } catch (ParseException e) {
                    response = error(Json.NULL, -32700, "Parse error");
                }
                send(exchange, response == null ? 202 : 200, response);
            }
        } catch (Exception e) {
            LOGGER.error("MCP request failed", e);
            send(exchange, 500, null);
        } finally {
            exchange.close();
        }
    }

    // Handles one JSON-RPC message, returns null for notifications
    JsonValue handleMessage(JsonValue message) {
        if (!message.isObject()) return error(Json.NULL, -32600, "Invalid request");

        JsonObject request = message.asObject();
        JsonValue id = request.get("id");
        JsonValue method = request.get("method");
        if (id == null) return null;
        if (method == null || !method.isString()) return error(id, -32600, "Invalid request");

        JsonValue paramsValue = request.get("params");
        JsonObject params = paramsValue != null && paramsValue.isObject() ? paramsValue.asObject() : new JsonObject();

        String name = method.asString();
        if ("initialize".equals(name)) {
            String requested = params.getString("protocolVersion", PROTOCOLS.get(0));
            return result(id, new JsonObject()
                    .add("protocolVersion", PROTOCOLS.contains(requested) ? requested : PROTOCOLS.get(0))
                    .add("capabilities", new JsonObject().add("tools", new JsonObject()))
                    .add("serverInfo", new JsonObject().add("name", PRODUCT_NAME).add("version", VERSION))
                    .add("instructions", INSTRUCTIONS));
        } else if ("ping".equals(name)) {
            return result(id, new JsonObject());
        } else if ("tools/list".equals(name)) {
            return result(id, new JsonObject().add("tools", McpTools.list()));
        } else if ("tools/call".equals(name)) {
            return result(id, callTool(params));
        }
        return error(id, -32601, "Method not found: " + name);
    }

    // A failed tool call is a result with isError set, so the client can read why and try again
    private static JsonObject callTool(JsonObject params) {
        String text;
        boolean isError = false;
        try {
            JsonValue args = params.get("arguments");
            text = McpTools.call(params.getString("name", ""),
                    args != null && args.isObject() ? args.asObject() : new JsonObject())
                    .toString(WriterConfig.PRETTY_PRINT);
        } catch (IllegalArgumentException e) {
            text = e.getMessage();
            isError = true;
        } catch (Exception e) {
            LOGGER.error("MCP tool call failed", e);
            text = e.toString();
            isError = true;
        }
        JsonArray content = new JsonArray().add(new JsonObject().add("type", "text").add("text", text));
        return new JsonObject().add("content", content).add("isError", isError);
    }

    private static JsonObject result(JsonValue id, JsonObject result) {
        return new JsonObject().add("jsonrpc", "2.0").add("id", id).add("result", result);
    }

    private static JsonObject error(JsonValue id, int code, String message) {
        return new JsonObject().add("jsonrpc", "2.0").add("id", id)
                .add("error", new JsonObject().add("code", code).add("message", message));
    }

    // Browsers send an Origin, refuse pages that are not served from this machine
    private static boolean isLocalOrigin(String origin) {
        try {
            String host = new URI(origin).getHost();
            return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
        } catch (Exception e) {
            return false;
        }
    }

    private static String readBody(InputStream in) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            body.write(buffer, 0, read);
        }
        return body.toString("UTF-8");
    }

    private static void send(HttpExchange exchange, int status, JsonValue body) throws IOException {
        if (body == null) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        byte[] bytes = body.toString().getBytes("UTF-8");
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
