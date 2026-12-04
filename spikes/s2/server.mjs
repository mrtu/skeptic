import { createServer } from 'http'
import { readFile } from 'fs/promises'
import { resolve, join } from 'path'
import { fileURLToPath } from 'url'
import { dirname } from 'path'

const __filename = fileURLToPath(import.meta.url)
const __dirname = dirname(__filename)

const PORT = process.env.PORT || 3000
const DIST_DIR = resolve(__dirname, 'dist')

// CSP policy to test
const CSP_POLICY = process.env.CSP_POLICY || "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; worker-src 'self' blob:; img-src 'self' data:; font-src 'self' data:"

const MIME_TYPES = {
  '.html': 'text/html',
  '.js': 'application/javascript',
  '.css': 'text/css',
  '.json': 'application/json',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.svg': 'image/svg+xml',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.ttf': 'font/ttf',
  '.ico': 'image/x-icon',
}

function getMimeType(path) {
  const ext = path.substring(path.lastIndexOf('.'))
  return MIME_TYPES[ext] || 'application/octet-stream'
}

const server = createServer(async (req, res) => {
  try {
    // Strip query string first
    const pathWithoutQuery = req.url.split('?')[0]
    let filePath = (pathWithoutQuery === '/' || pathWithoutQuery === '') ? '/index.html' : pathWithoutQuery
    filePath = join(DIST_DIR, filePath)

    const content = await readFile(filePath)
    const mimeType = getMimeType(filePath)

    res.writeHead(200, {
      'Content-Type': mimeType,
      'Content-Security-Policy': CSP_POLICY,
      'X-Content-Type-Options': 'nosniff',
    })
    res.end(content)
  } catch (error) {
    if (error.code === 'ENOENT') {
      res.writeHead(404, { 'Content-Type': 'text/plain' })
      res.end('Not Found')
    } else {
      res.writeHead(500, { 'Content-Type': 'text/plain' })
      res.end('Internal Server Error')
    }
  }
})

server.listen(PORT, () => {
  console.log(`Server running at http://localhost:${PORT}`)
  console.log(`CSP: ${CSP_POLICY}`)
})
