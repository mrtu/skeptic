# S3b - MCP HTTP Transport Compatibility Report

**Date:** 2026-12-04  
**Author:** Claude (agent)  
**Task:** Can the installed `claude` CLI list and call tools on Skeptic's in-process MCP server?

## Executive Summary

**PASS.** The modern `HttpServletMcpTransport` from MCP SDK 2.2.0 works with claude CLI 2.1.322. The transport does not support the stateful `initialize/initialized` handshake, but the claude CLI does not require it - it uses a stateless "modern" protocol with `server/discover` and direct tool calls.

## What Was Built

A Spring Boot 4.1 application with:
- MCP SDK 2.2.0 (`mcp-core` + `mcp-json-jackson3`)
- `io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport` at `/mcp`
- Bearer token authentication via servlet filter
- Two tools: `source(path, from, to)` and `submit_hint(kind, text)`
- 9 passing SDK client integration tests
- Raw HTTP protocol version tests
- Request logging filter for debugging

## Protocol Version Acceptance Table

| Protocol Version | Raw HTTP `initialize` Request | claude CLI 2.1.322 | Notes |
|---|---|---|---|
| 2026-07-28 | REJECTED | N/A (not sent) | "this server does not support the initialize handshake" |
| 2025-11-25 | REJECTED | N/A (not sent) | Same error |
| 2025-06-18 | REJECTED | N/A (not sent) | Same error |
| 2025-03-26 | REJECTED | N/A (not sent) | Same error |

**Key Finding:** The modern `HttpServletMcpTransport` explicitly rejects all `initialize` requests with error code -32022, stating "this server does not support the initialize handshake; supported protocol versions: 2026-07-28". This is not a protocol version mismatch - the transport is stateless and does not implement the stateful initialize/initialized handshake at all.

## Live Evidence

### Claude CLI Version
```
$ /Users/joao.rodrigues/.local/bin/claude --version
2.1.322 (Claude Code)
```

### Protocol Revision Used by CLI

The claude CLI 2.1.322 uses protocol version **2026-07-28**, passed in the `_meta` field of each request (not in a header):

```json
{
  "_meta": {
    "io.modelcontextprotocol/protocolVersion": "2026-07-28",
    "io.modelcontextprotocol/clientInfo": {
      "name": "claude-code",
      "title": "Claude Code",
      "version": "2.1.322"
    }
  }
}
```

### Request Sequence

The claude CLI did NOT send an `initialize` request. Instead:

1. **Discovery probe:** `{"method":"server/discover","params":{...}}`
2. **List tools:** `{"method":"tools/list","params":{...}}`
3. **Call tools:** `{"method":"tools/call","params":{"name":"source",...}}` and `{"method":"tools/call","params":{"name":"submit_hint",...}}`

All requests succeeded. Headers: `Accept: application/json, text/event-stream`, `Authorization: Bearer <token>`.

### Cost

**Total cost: $0.0056 USD** (recorded in `docs/COSTS.md`)

## Recommendation for APP-5

**Use `io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport`** as configured in this spike:

- **Transport:** Stateless HTTP POST at `/mcp`
- **Protocol version:** 2026-07-28 (in `_meta` field, not headers)
- **Authentication:** Bearer token in `Authorization` header
- **Headers required:** `Accept: application/json, text/event-stream`, `Authorization: Bearer <token>`

## Verdict

**PASS.** The modern HTTP transport works with claude CLI 2.1.322 using the stateless protocol.
