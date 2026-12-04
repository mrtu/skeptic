# contracts

Shared, language-neutral contracts (IMPLEMENTATION §3.2). Owned by the coordinator. Change them only through the process in IMPLEMENTATION §8.4.

| File | Content | Checked by |
|---|---|---|
| `openapi.yaml` | REST API (DESIGN §13) | `yarn lint:openapi` with `redocly.yaml`. Frontend types are generated from it. Backend contract tests validate responses |
| `mcp-tools.json` | MCP tool names, descriptions, input and output schemas (DESIGN §8) | `mcp` conformance tests. The addendum generator reads tool names from it |
| `claude-settings.schema.json` | Claude Code settings schema, copied verbatim from https://json.schemastore.org/claude-code-settings.json on 2026-12-04 | AI-2 validates generated `settings.json` before launch |
| `replay-format.md` | Recorded `gh`/`linear` calls and the shim lookup | AI-1 tests |

## Known gaps

- **`permissions.blockReadsOutsideWorkingDirectories` is not in the SchemaStore schema**, and `permissions` sets `additionalProperties: false`. The settings template in DESIGN §7.4 uses it. Either the schema lags the CLI or the key does not exist. S4 settles it against the installed `claude`. Until then AI-2 must not add the key silently: invalid settings are ignored in `-p`.
- `blockWritesOutsideWorkingDirectories` is in the schema.
