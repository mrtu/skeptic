export interface Metrics {
  timeToFirstPaint: number
  longTasks: number[]
  totalLongTaskTime: number
  memoryUsed: number
  monacoInstancesCount: number
  scrollFrameDrops: number
}

export class MetricsCollector {
  private longTasks: number[] = []
  private observer: PerformanceObserver | null = null
  private firstPaintTime: number = 0
  private scrollFrameDrops: number = 0
  private lastScrollTime: number = 0

  constructor() {
    this.setupLongTaskObserver()
    this.measureFirstPaint()
  }

  private setupLongTaskObserver() {
    if ('PerformanceObserver' in window && PerformanceObserver.supportedEntryTypes.includes('longtask')) {
      this.observer = new PerformanceObserver((list) => {
        for (const entry of list.getEntries()) {
          this.longTasks.push(entry.duration)
        }
      })
      this.observer.observe({ entryTypes: ['longtask'] })
    }
  }

  private measureFirstPaint() {
    if ('performance' in window && performance.getEntriesByType) {
      const paintEntries = performance.getEntriesByType('paint')
      const firstPaint = paintEntries.find(entry => entry.name === 'first-contentful-paint')
      if (firstPaint) {
        this.firstPaintTime = firstPaint.startTime
      }
    }
  }

  public trackScroll(callback: () => void) {
    let frameCount = 0
    let frameTime = performance.now()

    const checkFrameRate = () => {
      const now = performance.now()
      const elapsed = now - frameTime

      // If more than 16.67ms (60fps) has passed without a frame, count as dropped
      if (elapsed > 16.67 * 2) {
        this.scrollFrameDrops++
      }

      frameTime = now
      frameCount++

      if (frameCount < 300) { // Track for about 5 seconds at 60fps
        requestAnimationFrame(checkFrameRate)
      }
    }

    requestAnimationFrame(checkFrameRate)
    callback()
  }

  public getMetrics(): Metrics {
    const memory = (performance as any).memory
    const memoryUsed = memory ? memory.usedJSHeapSize / (1024 * 1024) : 0

    // Count Monaco instances by looking for Monaco containers in the DOM
    const monacoContainers = document.querySelectorAll('.monaco-editor')
    const monacoInstancesCount = monacoContainers.length

    return {
      timeToFirstPaint: this.firstPaintTime,
      longTasks: [...this.longTasks],
      totalLongTaskTime: this.longTasks.reduce((sum, task) => sum + task, 0),
      memoryUsed: Math.round(memoryUsed * 100) / 100,
      monacoInstancesCount,
      scrollFrameDrops: this.scrollFrameDrops,
    }
  }

  public disconnect() {
    if (this.observer) {
      this.observer.disconnect()
    }
  }

  public reset() {
    this.longTasks = []
    this.scrollFrameDrops = 0
    this.lastScrollTime = 0
  }
}

export function formatMetrics(metrics: Metrics): string {
  return `
Metrics:
- Time to First Paint: ${metrics.timeToFirstPaint.toFixed(2)}ms
- Long Tasks: ${metrics.longTasks.length} (total: ${metrics.totalLongTaskTime.toFixed(2)}ms)
- Memory Used: ${metrics.memoryUsed.toFixed(2)} MB
- Monaco Instances: ${metrics.monacoInstancesCount}
- Scroll Frame Drops: ${metrics.scrollFrameDrops}

Long Task Breakdown:
${metrics.longTasks.map((task, i) => `  Task ${i + 1}: ${task.toFixed(2)}ms`).join('\n') || '  None'}
  `.trim()
}
