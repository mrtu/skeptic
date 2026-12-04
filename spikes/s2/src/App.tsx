import { useState, useEffect } from 'react'
import { OptionA } from './options/OptionA'
import { OptionB } from './options/OptionB'
import { generateSyntheticDiff, type DiffData } from './data/generator'
import { MetricsCollector, formatMetrics, type Metrics } from './data/metrics'

type ViewMode = 'option-a' | 'option-b'

export function App() {
  // Check URL for option parameter
  const getInitialViewMode = (): ViewMode => {
    const params = new URLSearchParams(window.location.search)
    const option = params.get('option')
    if (option === 'a') return 'option-a'
    if (option === 'b') return 'option-b'
    return 'option-a'
  }

  const [viewMode, setViewMode] = useState<ViewMode>(getInitialViewMode())
  const [diffData, setDiffData] = useState<DiffData | null>(null)
  const [metricsCollector, setMetricsCollector] = useState<MetricsCollector | null>(null)
  const [currentMetrics, setCurrentMetrics] = useState<Metrics | null>(null)
  const [isScrolling, setIsScrolling] = useState(false)

  useEffect(() => {
    const data = generateSyntheticDiff()
    setDiffData(data)
  }, [])

  useEffect(() => {
    const collector = new MetricsCollector()
    setMetricsCollector(collector)

    return () => {
      collector.disconnect()
    }
  }, [])

  useEffect(() => {
    if (metricsCollector) {
      metricsCollector.reset()
    }
  }, [viewMode, metricsCollector])

  const handleViewMetrics = () => {
    if (metricsCollector) {
      const metrics = metricsCollector.getMetrics()
      setCurrentMetrics(metrics)
      console.log('Current Metrics:', metrics)
      alert(formatMetrics(metrics))
    }
  }

  const handleTestScroll = () => {
    if (metricsCollector) {
      setIsScrolling(true)
      metricsCollector.trackScroll(() => {
        window.scrollTo({ top: 0, behavior: 'smooth' })
        setTimeout(() => {
          window.scrollTo({ top: document.body.scrollHeight, behavior: 'smooth' })
          setTimeout(() => {
            setIsScrolling(false)
          }, 3000)
        }, 2000)
      })
    }
  }

  const handleExportMetrics = () => {
    if (currentMetrics) {
      const blob = new Blob([JSON.stringify(currentMetrics, null, 2)], { type: 'application/json' })
      const url = URL.createObjectURL(blob)
      const a = document.createElement('a')
      a.href = url
      a.download = `s2-metrics-${viewMode}-${Date.now()}.json`
      a.click()
      URL.revokeObjectURL(url)
    }
  }

  if (!diffData) {
    return <div style={{ padding: '24px' }}>Generating synthetic diff data...</div>
  }

  return (
    <div>
      <div
        style={{
          position: 'sticky',
          top: 0,
          background: '#fff',
          borderBottom: '2px solid #ddd',
          padding: '16px',
          zIndex: 1000,
          boxShadow: '0 2px 4px rgba(0,0,0,0.1)',
        }}
      >
        <div style={{ maxWidth: '1400px', margin: '0 auto' }}>
          <h1 style={{ margin: '0 0 16px 0', fontSize: '24px' }}>S2 Monaco Performance Spike</h1>
          <div style={{ display: 'flex', gap: '12px', alignItems: 'center', flexWrap: 'wrap' }}>
            <button
              onClick={() => setViewMode('option-a')}
              style={{
                padding: '10px 20px',
                background: viewMode === 'option-a' ? '#28a745' : '#fff',
                color: viewMode === 'option-a' ? '#fff' : '#000',
                border: '1px solid #28a745',
                borderRadius: '4px',
                cursor: 'pointer',
                fontWeight: viewMode === 'option-a' ? 'bold' : 'normal',
              }}
            >
              Option A: Monaco Per File
            </button>
            <button
              onClick={() => setViewMode('option-b')}
              style={{
                padding: '10px 20px',
                background: viewMode === 'option-b' ? '#007bff' : '#fff',
                color: viewMode === 'option-b' ? '#fff' : '#000',
                border: '1px solid #007bff',
                borderRadius: '4px',
                cursor: 'pointer',
                fontWeight: viewMode === 'option-b' ? 'bold' : 'normal',
              }}
            >
              Option B: Lightweight Stacked
            </button>
            <div style={{ borderLeft: '1px solid #ddd', height: '40px', margin: '0 8px' }}></div>
            <button
              onClick={handleTestScroll}
              disabled={isScrolling}
              style={{
                padding: '10px 20px',
                background: '#ffc107',
                color: '#000',
                border: '1px solid #ffc107',
                borderRadius: '4px',
                cursor: isScrolling ? 'not-allowed' : 'pointer',
                opacity: isScrolling ? 0.5 : 1,
              }}
            >
              {isScrolling ? 'Scrolling...' : 'Test Scroll'}
            </button>
            <button
              onClick={handleViewMetrics}
              style={{
                padding: '10px 20px',
                background: '#6c757d',
                color: '#fff',
                border: '1px solid #6c757d',
                borderRadius: '4px',
                cursor: 'pointer',
              }}
            >
              View Metrics
            </button>
            {currentMetrics && (
              <button
                onClick={handleExportMetrics}
                style={{
                  padding: '10px 20px',
                  background: '#17a2b8',
                  color: '#fff',
                  border: '1px solid #17a2b8',
                  borderRadius: '4px',
                  cursor: 'pointer',
                }}
              >
                Export Metrics
              </button>
            )}
          </div>
          <div style={{ marginTop: '12px', fontSize: '14px', color: '#666' }}>
            {diffData.files.length} files, {diffData.findings.length} findings
            {currentMetrics && (
              <span style={{ marginLeft: '16px' }}>
                | Monaco instances: {currentMetrics.monacoInstancesCount}
                | Memory: {currentMetrics.memoryUsed.toFixed(2)} MB
                | Long tasks: {currentMetrics.longTasks.length}
              </span>
            )}
          </div>
        </div>
      </div>

      {viewMode === 'option-a' && <OptionA files={diffData.files} findings={diffData.findings} />}
      {viewMode === 'option-b' && <OptionB files={diffData.files} findings={diffData.findings} />}
    </div>
  )
}
