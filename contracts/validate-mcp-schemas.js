#!/usr/bin/env node
/**
 * Validates mcp-tools.json input schemas do not contain constraint keywords
 * that cause MCP protocol errors (S3 finding).
 *
 * Forbidden keywords in inputSchema: enum, maxLength, minLength, pattern, minimum, maximum
 * These must be documented in descriptions and validation blocks instead.
 */

const fs = require('fs')
const path = require('path')

const mcpToolsPath = path.join(__dirname, 'mcp-tools.json')
const mcpTools = JSON.parse(fs.readFileSync(mcpToolsPath, 'utf8'))

const FORBIDDEN_KEYWORDS = ['enum', 'maxLength', 'minLength', 'pattern', 'minimum', 'maximum']

function checkForForbiddenKeywords(obj, path = '', parentKey = null, inValidationBlock = false) {
  const violations = []

  if (typeof obj !== 'object' || obj === null) {
    return violations
  }

  for (const key of Object.keys(obj)) {
    // Skip the validation block itself - it's allowed to have constraint keywords
    if (key === 'validation' && !path.includes('.')) {
      continue
    }

    // Only flag forbidden keywords when they're used as JSON Schema constraints
    // (i.e., as siblings of "type"), not when they're property names (under "properties")
    const isConstraintKeyword = !inValidationBlock &&
                                 FORBIDDEN_KEYWORDS.includes(key) &&
                                 parentKey !== 'properties' &&
                                 parentKey !== 'items' &&
                                 !path.includes('properties.') &&
                                 !path.includes('items.')

    if (isConstraintKeyword) {
      violations.push({ path, keyword: key, value: obj[key] })
    }

    // Recurse into nested objects and arrays
    const newPath = path ? `${path}.${key}` : key
    const isInValidation = inValidationBlock || key === 'validation'
    if (typeof obj[key] === 'object' && obj[key] !== null) {
      violations.push(...checkForForbiddenKeywords(obj[key], newPath, key, isInValidation))
    }
  }

  return violations
}

let hasErrors = false

for (const tool of mcpTools.tools) {
  if (!tool.inputSchema) {
    continue
  }

  const violations = checkForForbiddenKeywords(tool.inputSchema)

  if (violations.length > 0) {
    hasErrors = true
    console.error(`\nTool '${tool.name}' has forbidden constraint keywords in inputSchema:`)
    for (const violation of violations) {
      console.error(`  ${violation.path}.${violation.keyword}: ${JSON.stringify(violation.value)}`)
    }
    console.error(`  These must be moved to descriptions and validation blocks (S3 finding).`)
  }
}

if (hasErrors) {
  console.error('\nValidation failed: forbidden constraint keywords found in inputSchemas.')
  console.error('See contracts/validate-mcp-schemas.js for details.')
  process.exit(1)
}

console.log(`✓ mcp-tools.json validated: no forbidden constraint keywords in ${mcpTools.tools.length} input schemas`)
