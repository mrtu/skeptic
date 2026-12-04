import { test, expect } from '@playwright/test'

test.describe('Monaco DiffEditor Performance', () => {
  let cspViolations: string[] = []

  test.beforeEach(async ({ page }) => {
    cspViolations = []

    // Listen for CSP violations
    await page.on('console', (msg) => {
      if (msg.type() === 'error' && msg.text().includes('Content Security Policy')) {
        cspViolations.push(msg.text())
      }
    })

    // Listen for securitypolicyviolation events
    await page.addInitScript(() => {
      document.addEventListener('securitypolicyviolation', (e) => {
        console.error('CSP Violation:', {
          violatedDirective: e.violatedDirective,
          blockedURI: e.blockedURI,
          documentURI: e.documentURI,
          effectiveDirective: e.effectiveDirective,
        })
      })
    })
  })

  test('Option A - Monaco per file', async ({ page }) => {
    // Navigate to Option A
    await page.goto('http://localhost:3000/?option=a')

    // Wait for initial render
    await page.waitForSelector('h2:has-text("Option A:")')

    // Get initial metrics
    const initialMetrics = await page.evaluate(() => {
      const memory = (performance as any).memory
      return {
        usedJSHeapSize: memory ? memory.usedJSHeapSize : 0,
        totalJSHeapSize: memory ? memory.totalJSHeapSize : 0,
      }
    })

    console.log('Option A - Initial memory:', {
      used: `${(initialMetrics.usedJSHeapSize / 1024 / 1024).toFixed(2)} MB`,
    })

    // Count initial Monaco instances
    const initialMonacoCount = await page.locator('.monaco-editor').count()
    console.log('Option A - Initial Monaco instances:', initialMonacoCount)

    // Scroll through all files
    await page.evaluate(() => {
      window.scrollTo({ top: document.body.scrollHeight, behavior: 'smooth' })
    })

    // Wait for scroll to complete and editors to mount
    await page.waitForTimeout(3000)

    // Get metrics after scroll
    const scrollMetrics = await page.evaluate(() => {
      const memory = (performance as any).memory
      return {
        usedJSHeapSize: memory ? memory.usedJSHeapSize : 0,
        totalJSHeapSize: memory ? memory.totalJSHeapSize : 0,
      }
    })

    const totalMonacoCount = await page.locator('.monaco-editor').count()

    console.log('Option A - After scroll:', {
      memory: `${(scrollMetrics.usedJSHeapSize / 1024 / 1024).toFixed(2)} MB`,
      memoryGrowth: `${((scrollMetrics.usedJSHeapSize - initialMetrics.usedJSHeapSize) / 1024 / 1024).toFixed(2)} MB`,
      monacoInstances: totalMonacoCount,
    })

    // Measure long tasks
    const longTasks = await page.evaluate(() => {
      return new Promise((resolve) => {
        const tasks: number[] = []
        const observer = new PerformanceObserver((list) => {
          for (const entry of list.getEntries()) {
            if (entry.duration > 50) {
              tasks.push(entry.duration)
            }
          }
        })
        observer.observe({ entryTypes: ['longtask'] })

        setTimeout(() => {
          observer.disconnect()
          resolve(tasks)
        }, 2000)
      })
    })

    console.log('Option A - Long tasks:', longTasks)

    // Check CSP violations
    expect(cspViolations, 'Should have zero CSP violations').toHaveLength(0)
  })

  test('Option B - Lightweight stacked diff', async ({ page }) => {
    // Navigate to Option B
    await page.goto('http://localhost:3000/?option=b')

    // Wait for initial render
    await page.waitForSelector('h2:has-text("Option B:")')

    // Get initial metrics
    const initialMetrics = await page.evaluate(() => {
      const memory = (performance as any).memory
      return {
        usedJSHeapSize: memory ? memory.usedJSHeapSize : 0,
        totalJSHeapSize: memory ? memory.totalJSHeapSize : 0,
      }
    })

    console.log('Option B - Initial memory:', {
      used: `${(initialMetrics.usedJSHeapSize / 1024 / 1024).toFixed(2)} MB`,
    })

    // Count initial Monaco instances (should be 0)
    const initialMonacoCount = await page.locator('.monaco-editor').count()
    console.log('Option B - Initial Monaco instances:', initialMonacoCount)
    expect(initialMonacoCount).toBe(0)

    // Scroll through all files
    const startTime = Date.now()
    await page.evaluate(() => {
      window.scrollTo({ top: document.body.scrollHeight, behavior: 'smooth' })
    })
    await page.waitForTimeout(2000)

    // Get metrics after scroll
    const scrollMetrics = await page.evaluate(() => {
      const memory = (performance as any).memory
      return {
        usedJSHeapSize: memory ? memory.usedJSHeapSize : 0,
      }
    })

    const scrollMonacoCount = await page.locator('.monaco-editor').count()

    console.log('Option B - After scroll:', {
      memory: `${(scrollMetrics.usedJSHeapSize / 1024 / 1024).toFixed(2)} MB`,
      memoryGrowth: `${((scrollMetrics.usedJSHeapSize - initialMetrics.usedJSHeapSize) / 1024 / 1024).toFixed(2)} MB`,
      monacoInstances: scrollMonacoCount,
    })

    expect(scrollMonacoCount).toBe(0)

    // Expand one file
    const firstFileHeader = page.locator('div[style*="cursor: pointer"]').first()
    await firstFileHeader.click()

    // Wait for Monaco to mount
    await page.waitForSelector('.monaco-editor', { timeout: 5000 })

    // Measure focus time
    const focusEndTime = Date.now()
    const focusTime = focusEndTime - startTime

    // Get metrics after expansion
    const expandedMetrics = await page.evaluate(() => {
      const memory = (performance as any).memory
      return {
        usedJSHeapSize: memory ? memory.usedJSHeapSize : 0,
      }
    })

    const expandedMonacoCount = await page.locator('.monaco-editor').count()

    console.log('Option B - After expanding one file:', {
      memory: `${(expandedMetrics.usedJSHeapSize / 1024 / 1024).toFixed(2)} MB`,
      memoryIncrease: `${((expandedMetrics.usedJSHeapSize - scrollMetrics.usedJSHeapSize) / 1024 / 1024).toFixed(2)} MB`,
      monacoInstances: expandedMonacoCount,
      focusTime: `${focusTime}ms`,
    })

    // Monaco diff editor typically creates 3 editors (original, modified, and diff navigator)
    expect(expandedMonacoCount).toBeGreaterThan(0)

    // Check CSP violations
    expect(cspViolations, 'Should have zero CSP violations').toHaveLength(0)
  })

  test('CSP violation detection', async ({ page }) => {
    // This test verifies that CSP violations are properly caught
    await page.goto('http://localhost:3000/?option=b')

    await page.waitForSelector('h2')

    // Wait a bit for any violations to be reported
    await page.waitForTimeout(2000)

    console.log('CSP violations detected:', cspViolations.length)
    if (cspViolations.length > 0) {
      console.log('Violations:', cspViolations)
    }

    // Assert zero violations
    expect(cspViolations, 'Production build should have zero CSP violations').toHaveLength(0)
  })

  test('Render performance', async ({ page }) => {
    // Test initial render time
    const startTime = Date.now()
    await page.goto('http://localhost:3000/?option=b')
    await page.waitForSelector('h2:has-text("Option B:")')
    const renderTime = Date.now() - startTime

    console.log('Initial render time:', `${renderTime}ms`)

    // Get navigation timing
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

    expect(renderTime).toBeLessThan(5000) // Should render within 5 seconds
  })
})
