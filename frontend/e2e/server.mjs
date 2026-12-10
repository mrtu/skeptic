import { createServer } from 'http'
import { readFileSync } from 'fs'
import { dirname, join } from 'path'
import { fileURLToPath } from 'url'

const __dirname = dirname(fileURLToPath(import.meta.url))
const distPath = join(__dirname, '../dist')
const cspPath = join(__dirname, '../../contracts/csp.txt')

// Read CSP from contracts/csp.txt
const baseCSP = readFileSync(cspPath, 'utf-8').trim()

const mimeTypes = {
  '.html': 'text/html',
  '.js': 'application/javascript',
  '.css': 'text/css',
  '.json': 'application/json',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.svg': 'image/svg+xml',
  '.ico': 'image/x-icon',
}

function getMimeType(path) {
  const ext = path.substring(path.lastIndexOf('.'))
  return mimeTypes[ext] || 'application/octet-stream'
}

const server = createServer((req, res) => {
  const url = new URL(req.url, 'http://localhost')
  // Always the exact policy from contracts/csp.txt
  const csp = baseCSP

  // Serve files from dist/
  let filePath = url.pathname === '/' ? '/index.html' : url.pathname

  // Handle client-side routing - serve index.html for non-asset paths
  if (!filePath.includes('.')) {
    filePath = '/index.html'
  }

  const fullPath = join(distPath, filePath)

  try {
    const content = readFileSync(fullPath)
    const mimeType = getMimeType(filePath)

    res.writeHead(200, {
      'Content-Type': mimeType,
      'Content-Security-Policy': csp,
      'Cache-Control': 'no-cache',
    })
    res.end(content)
  } catch (err) {
    if (err.code === 'ENOENT') {
      // File not found, serve index.html for SPA routing
      try {
        const indexContent = readFileSync(join(distPath, 'index.html'))
        res.writeHead(200, {
          'Content-Type': 'text/html',
          'Content-Security-Policy': csp,
          'Cache-Control': 'no-cache',
        })
        res.end(indexContent)
      } catch {
        res.writeHead(404)
        res.end('Not found')
      }
    } else {
      res.writeHead(500)
      res.end('Server error')
    }
  }
})

const PORT = Number(process.env.E2E_PORT) || 7780
server.listen(PORT, () => {
  console.log(`Server running at http://127.0.0.1:${PORT}/`)
})
