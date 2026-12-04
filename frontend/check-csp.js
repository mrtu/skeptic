#!/usr/bin/env node

/**
 * Check that the built index.html contains no inline scripts or styles that would violate
 * a strict CSP (Content-Security-Policy: default-src 'self').
 *
 * Usage: node check-csp.js
 */

import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'

const indexPath = resolve('dist/index.html')

try {
  const html = readFileSync(indexPath, 'utf-8')

  const errors = []

  // Check for inline script tags (not type="module" src="...")
  const inlineScriptRegex = /<script(?!\s+[^>]*src=)[^>]*>[\s\S]*?<\/script>/gi
  const inlineScripts = html.match(inlineScriptRegex)
  if (inlineScripts) {
    errors.push(`Found ${inlineScripts.length} inline script(s):`)
    inlineScripts.forEach((s) => errors.push(`  ${s.substring(0, 100)}...`))
  }

  // Check for inline styles (not <link rel="stylesheet">)
  const inlineStyleRegex = /<style[^>]*>[\s\S]*?<\/style>/gi
  const inlineStyles = html.match(inlineStyleRegex)
  if (inlineStyles) {
    errors.push(`Found ${inlineStyles.length} inline style(s):`)
    inlineStyles.forEach((s) => errors.push(`  ${s.substring(0, 100)}...`))
  }

  // Check for style attributes
  const styleAttrRegex = /\sstyle=["'][^"']+["']/gi
  const styleAttrs = html.match(styleAttrRegex)
  if (styleAttrs) {
    errors.push(`Found ${styleAttrs.length} style attribute(s):`)
    styleAttrs.slice(0, 5).forEach((s) => errors.push(`  ${s}`))
    if (styleAttrs.length > 5) {
      errors.push(`  ... and ${styleAttrs.length - 5} more`)
    }
  }

  // Check for on* event handlers
  const eventHandlerRegex = /\son\w+\s*=\s*["'][^"']*["']/gi
  const eventHandlers = html.match(eventHandlerRegex)
  if (eventHandlers) {
    errors.push(`Found ${eventHandlers.length} inline event handler(s):`)
    eventHandlers.forEach((h) => errors.push(`  ${h}`))
  }

  if (errors.length > 0) {
    console.error('CSP violation detected in dist/index.html:\n')
    console.error(errors.join('\n'))
    console.error('\nThe build contains inline scripts or styles that violate default-src "self".')
    process.exit(1)
  }

  console.log('✓ No CSP violations found in dist/index.html')
  process.exit(0)
} catch (err) {
  if (err.code === 'ENOENT') {
    console.error('Error: dist/index.html not found. Run yarn build first.')
  } else {
    console.error(`Error reading dist/index.html: ${err.message}`)
  }
  process.exit(1)
}
