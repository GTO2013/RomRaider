# MCP server

The editor can expose the open ROMs to an MCP client, so an AI assistant can read and tune tables
while you watch. The server runs inside the editor and listens on 127.0.0.1 only.

## Turning it on

Settings > MCP: tick "Enable MCP server", pick a port (default 23273) and Apply. The setting is
kept, so the server starts with the editor.

Add the server to your MCP client as a Streamable HTTP server at:

```
http://127.0.0.1:23273/mcp
```

## What it can do

| Group | Tools |
|---|---|
| ROMs | `roms_list`, `rom_open`, `rom_save`, `rom_close` |
| Tables | `tables_list`, `table_read`, `table_write`, `table_modified`, `table_switch` |
| Editor | `table_open`, `editor_selection` |

- Every table that is changed is opened in the editor with the changed cells selected.
- Values are the converted values the editor shows; `raw` gives the stored ones. 3D values are
  rows, `values[y][x]`.
- Edits change the open image only. `rom_save` writes the file and updates the checksums like
  File > Save.
- The tools use the editor's own functions, so a dialog the editor shows (no matching definition,
  invalid checksum) has to be answered in the editor before the call returns.
- A definition is edited as XML. After a change, `rom_close` and `rom_open` load it again.
