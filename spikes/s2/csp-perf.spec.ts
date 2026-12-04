import { test, expect } from '@playwright/test'

test.describe('CSP and Performance', () => {
  let cspViolations: any[] = []

  test.beforeEach(async ({ page }) => {
    cspViolations = []

    // Listen for CSP violations
    page.on('console', (msg) => {
      if (msg.type() === 'error' && msg.text().includes('CSP Violation')) {
        const match = msg.text().match(/CSP Violation: (.+)/)
        if (match) {
          try {
            cspViolations.push(JSON.parse(match[1].replace(/(\w+):/g, '"$1":')))
          } catch {
            cspViolations.push({ raw: match[1] })
          }
        }
      }
    })

    await page.addInitScript(() => {
      document.addEventListener('securitypolicyviolation', (e) => {
        console.error('CSP Violation:', JSON.stringify({
          violatedDirective: e.violatedDirective,
          blockedURI: e.blockedURI,
          effectiveDirective: e.effectiveDirective,
        }))
      })
    })
  })

  test('CSP - no violations with unsafe-inline for style-src', async ({ page }) => {
    console.log('Loading Option B...')
    await page.goto('http://localhost:3000/?option=b', { waitUntil: 'networkidle' })

    // Wait for render
    await page.waitForSelector('h2:has-text("Option B:")', { timeout: 60000 })

    // Wait for any violations to be reported
    await page.waitForTimeout(2000)

    console.log(`CSP violations detected: ${cspViolations.length}`)
    if (cspViolations.length > 0) {
      console.log('Violations:', JSON.stringify(cspViolations, null, 2))
    }

    // Assert zero violations
    expect(cspViolations).toHaveLength(0)
  })

  test('Option B - Performance metrics', async ({ page }) => {
    await page.goto('http://localhost:3000/?option=b', { waitUntil: 'networkidle' })

    // Wait for initial render
    await page.waitForSelector('h2:has-text("Option B:")', { timeout: 60000 })

    // Get initial metrics
    const initialMetrics = await page.evaluate(() => {
      const memory = (performance as any).memory
      const monacoCount = document.querySelectorAll('.monaco-editor').length
      return {
        usedJSHeapSize: memory ? memory.usedJSHeapSize : 0,
        monacoInstances: monacoCount,
      }
    })

    console.log('Option B - Initial state:', {
      memory: `${(initialMetrics.usedJSHeapSize / 1024 / 1024).toFixed(2)} MB`,
      monacoInstances: initialMetrics.monacoInstances,
    })

    expect(initialMetrics.monacoInstances).toBe(0)

    // Scroll through (don't wait for all files)
    await page.evaluate(() => {
      window.scrollTo({ top: document.body.scrollHeight / 2, behavior: 'smooth' })
    })
    await page.waitForTimeout(1000)

    const scrollMetrics = await page.evaluate(() => {
      const memory = (performance as any).memory
      const monacoCount = document.querySelectorAll('.monaco-editor').length
      return {
        usedJSHeapSize: memory ? memory.usedJSHeapSize : 0,
        monacoInstances: monacoCount,
      }
    })

    console.log('Option B - After scroll:', {
      memory: `${(scrollMetrics.usedJSHeapSize / 1024 / 1024).toFixed(2)} MB`,
      memoryGrowth: `${((scrollMetrics.usedJSHeapSize - initialMetrics.usedJSHeapSize) / 1024 / 1024).toFixed(2)} MB`,
      monacoInstances: scrollMetrics.monacoInstances,
    })

    // Should still be 0 after scrolling
    expect(scrollMetrics.monacoInstances).toBe(0)

    // Expand first file
    await page.click('div[style*="cursor: pointer"]')
    await page.waitForSelector('.monaco-editor', { timeout: 10000 })

    const expandedMetrics = await page.evaluate(() => {
      const memory = (performance as any).memory
      const monacoCount = document.querySelectorAll('.monaco-editor').length
      return {
        usedJSHeapSize: memory ? memory.usedJSHeapSize : 0,
        monacoInstances: monacoCount,
      }
    })

    console.log('Option B - After expanding one file:', {
      memory: `${(expandedMetrics.usedJSHeapSize / 1024 / 1024).toFixed(2)} MB`,
      memoryIncrease: `${((expandedMetrics.usedJSHeapSize - scrollMetrics.usedJSHeapSize) / 1024 / 1024).toFixed(2)} MB`,
      monacoInstances: expandedMetrics.monacoInstances,
    })

    expect(expandedMetrics.monacoInstances).toBeGreaterThan(0)

    // Check CSP violations
    expect(cspViolations).toHaveLength(0)
  })

  test('Render performance', async ({ page }) => {
    const startTime = Date.now()
    await page.goto('http://localhost:3000/?option=b', { waitUntil: 'networkidle' })
    await page.waitForSelector('h2:has-text("Option B:")', { timeout: 60000 })
    const renderTime = Date.now() - startTime

    console.log('Initial render time:', `${renderTime}ms`)

    const timing = await page.evaluate(() => {
      const perf = performance.getEntriesByType('navigation')[0] as PerformanceNavigationTiming
      return {
        domContentLoaded: perf.domContentLoadedEventEnd - perf.fetchStart,
        loadComplete: perf.loadEventEnd - perf.fetchStart,
      }
    })

    console.log('Navigation timing:', {
      domContentLoaded: `${timing.domContentLoaded.toFixed(0)}ms`,
      loadComplete: `${timing.loadComplete.toFixed(0)}ms`,
    })

    expect(renderTime).toBeLessThan(10000)
    expect(cspViolations).toHaveLength(0)
  })
})
