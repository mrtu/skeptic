import { test, expect } from '@playwright/test'
import { writeFileSync } from 'fs'

interface Measurements {
  option: string
  timeToFirstDiff: number
  timeToFullRender: number
  longTasksDuringLoad: number[]
  longTasksDuringScroll: number[]
  heapAfterLoad: number
  heapAfterFocus: number
  timeToFocus: number
  monacoInstancesAfterLoad: number
  monacoInstancesAfterScroll: number
  monacoInstancesAfterFocus: number
}

async function measureOption(page: any, option: 'a' | 'b'): Promise<Measurements> {
  const longTasksDuringLoad: number[] = []
  const longTasksDuringScroll: number[] = []

  // Set up performance observer for long tasks
  await page.addInitScript(() => {
    (window as any).longTasksLoad = []
    (window as any).longTasksScroll = []
    (window as any).scrollPhase = false

    const observer = new PerformanceObserver((list) => {
      for (const entry of list.getEntries()) {
        if (entry.duration > 50) {
          if ((window as any).scrollPhase) {
            (window as any).longTasksScroll.push(entry.duration)
          } else {
            (window as any).longTasksLoad.push(entry.duration)
          }
        }
      }
    })
    observer.observe({ entryTypes: ['longtask'] })
  })

  const startTime = Date.now()

  // Navigate
  await page.goto(`http://localhost:3000/?option=${option}`, { waitUntil: 'domcontentloaded' })

  // Wait for page header
  await page.waitForSelector(`h2:has-text("Option ${option === 'a' ? 'A:' : 'B:'}")`, { timeout: 90000 })
  const timeToFirstDiff = Date.now() - startTime

  // Wait for page to be fully rendered (wait for network idle)
  await page.waitForLoadState('networkidle', { timeout: 90000 })

  // Additional wait for rendering to settle
  await page.waitForTimeout(2000)

  const timeToFullRender = Date.now() - startTime

  // Get heap after load
  const afterLoad = await page.evaluate(() => {
    const memory = (performance as any).memory
    return {
      heap: memory ? memory.usedJSHeapSize : 0,
      monacoCount: document.querySelectorAll('.monaco-editor').length,
      longTasks: (window as any).longTasksLoad,
    }
  })

  const heapAfterLoad = afterLoad.heap
  const monacoInstancesAfterLoad = afterLoad.monacoCount
  if (afterLoad.longTasks && afterLoad.longTasks.length > 0) {
    longTasksDuringLoad.push(...afterLoad.longTasks)
  }

  // Start scroll phase
  await page.evaluate(() => {
    (window as any).scrollPhase = true
  })

  // Scroll to bottom
  await page.evaluate(() => {
    window.scrollTo({ top: document.body.scrollHeight, behavior: 'smooth' })
  })

  await page.waitForTimeout(3000) // Wait for scroll to complete

  // Get metrics after scroll
  const afterScroll = await page.evaluate(() => {
    const memory = (performance as any).memory
    return {
      monacoCount: document.querySelectorAll('.monaco-editor').length,
      longTasks: (window as any).longTasksScroll,
    }
  })

  const monacoInstancesAfterScroll = afterScroll.monacoCount
  if (afterScroll.longTasks && afterScroll.longTasks.length > 0) {
    longTasksDuringScroll.push(...afterScroll.longTasks)
  }

  // End scroll phase
  await page.evaluate(() => {
    (window as any).scrollPhase = false
  })

  // Scroll back to top
  await page.evaluate(() => {
    window.scrollTo({ top: 0, behavior: 'instant' })
  })

  // Focus on first file
  const focusStartTime = Date.now()

  if (option === 'a') {
    // For Option A, Monaco is already there, just scroll to it
    await page.waitForSelector('.monaco-diff-editor')
  } else {
    // For Option B, click to expand
    await page.click('div[style*="cursor: pointer"]')
    // Wait for Monaco to appear (check count increases from 0)
    await page.waitForFunction(() => document.querySelectorAll('.monaco-editor').length > 0, { timeout: 10000 })
  }

  const timeToFocus = Date.now() - focusStartTime

  // Get heap after focus
  const afterFocus = await page.evaluate(() => {
    const memory = (performance as any).memory
    return {
      heap: memory ? memory.usedJSHeapSize : 0,
      monacoCount: document.querySelectorAll('.monaco-editor').length,
    }
  })

  const heapAfterFocus = afterFocus.heap
  const monacoInstancesAfterFocus = afterFocus.monacoCount

  return {
    option: option === 'a' ? 'Option A' : 'Option B',
    timeToFirstDiff,
    timeToFullRender,
    longTasksDuringLoad,
    longTasksDuringScroll,
    heapAfterLoad,
    heapAfterFocus,
    timeToFocus,
    monacoInstancesAfterLoad,
    monacoInstancesAfterScroll,
    monacoInstancesAfterFocus,
  }
}

test.describe('Performance Measurements', () => {
  test('Option A - Full measurements', async ({ page }) => {
    const measurements = await measureOption(page, 'a')

    console.log('\n=== Option A Measurements ===')
    console.log(`Time to first diff visible: ${measurements.timeToFirstDiff}ms`)
    console.log(`Time to full render: ${measurements.timeToFullRender}ms`)
    console.log(`Long tasks during load: ${measurements.longTasksDuringLoad.length} (total: ${measurements.longTasksDuringLoad.reduce((a, b) => a + b, 0).toFixed(0)}ms)`)
    console.log(`Long tasks during scroll: ${measurements.longTasksDuringScroll.length} (total: ${measurements.longTasksDuringScroll.reduce((a, b) => a + b, 0).toFixed(0)}ms)`)
    console.log(`Heap after load: ${(measurements.heapAfterLoad / 1024 / 1024).toFixed(2)} MB`)
    console.log(`Heap after focus: ${(measurements.heapAfterFocus / 1024 / 1024).toFixed(2)} MB`)
    console.log(`Time to focus file: ${measurements.timeToFocus}ms`)
    console.log(`Monaco instances after load: ${measurements.monacoInstancesAfterLoad}`)
    console.log(`Monaco instances after scroll: ${measurements.monacoInstancesAfterScroll}`)
    console.log(`Monaco instances after focus: ${measurements.monacoInstancesAfterFocus}`)

    // Write measurements to file for the report
    writeFileSync('/tmp/option-a-measurements.json', JSON.stringify(measurements, null, 2))
  })

  test('Option B - Full measurements', async ({ page }) => {
    const measurements = await measureOption(page, 'b')

    console.log('\n=== Option B Measurements ===')
    console.log(`Time to first diff visible: ${measurements.timeToFirstDiff}ms`)
    console.log(`Time to full render: ${measurements.timeToFullRender}ms`)
    console.log(`Long tasks during load: ${measurements.longTasksDuringLoad.length} (total: ${measurements.longTasksDuringLoad.reduce((a, b) => a + b, 0).toFixed(0)}ms)`)
    console.log(`Long tasks during scroll: ${measurements.longTasksDuringScroll.length} (total: ${measurements.longTasksDuringScroll.reduce((a, b) => a + b, 0).toFixed(0)}ms)`)
    console.log(`Heap after load: ${(measurements.heapAfterLoad / 1024 / 1024).toFixed(2)} MB`)
    console.log(`Heap after focus: ${(measurements.heapAfterFocus / 1024 / 1024).toFixed(2)} MB`)
    console.log(`Time to focus file: ${measurements.timeToFocus}ms`)
    console.log(`Monaco instances after load: ${measurements.monacoInstancesAfterLoad}`)
    console.log(`Monaco instances after scroll: ${measurements.monacoInstancesAfterScroll}`)
    console.log(`Monaco instances after focus: ${measurements.monacoInstancesAfterFocus}`)

    // Write measurements to file for the report
    writeFileSync('/tmp/option-b-measurements.json', JSON.stringify(measurements, null, 2))
  })
})
