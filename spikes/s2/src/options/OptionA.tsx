import { useEffect, useRef, useState } from 'react'
import { DiffEditor } from '@monaco-editor/react'
import type { editor as MonacoEditor } from 'monaco-editor'
import type { FileDiff, Finding } from '../data/generator'

interface FileDiffProps {
  file: FileDiff
  findings: Finding[]
  index: number
}

function LazyFileDiff({ file, findings, index }: FileDiffProps) {
  const [isVisible, setIsVisible] = useState(false)
  const containerRef = useRef<HTMLDivElement>(null)
  const editorRef = useRef<MonacoEditor.IStandaloneDiffEditor | null>(null)

  useEffect(() => {
    const observer = new IntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (entry.isIntersecting) {
            setIsVisible(true)
            observer.disconnect()
          }
        })
      },
      { rootMargin: '500px' }
    )

    if (containerRef.current) {
      observer.observe(containerRef.current)
    }

    return () => observer.disconnect()
  }, [])

  const handleEditorDidMount = (editor: MonacoEditor.IStandaloneDiffEditor) => {
    editorRef.current = editor

    // Add view zones for findings
    const modifiedEditor = editor.getModifiedEditor()
    const viewZones: string[] = []

    findings.forEach((finding) => {
      modifiedEditor.changeViewZones((accessor) => {
        const domNode = document.createElement('div')
        domNode.style.background = finding.severity === 'B' ? '#fee' : finding.severity === 'W' ? '#ffa' : '#ffe'
        domNode.style.padding = '8px'
        domNode.style.border = '1px solid #ccc'
        domNode.style.borderRadius = '4px'
        domNode.style.margin = '4px 0'
        domNode.innerHTML = `
          <strong>${finding.severity}${finding.id}</strong>: ${finding.message}
        `

        const zoneId = accessor.addZone({
          afterLineNumber: finding.line,
          heightInPx: 40,
          domNode,
        })
        viewZones.push(zoneId)
      })
    })

    // Cleanup on unmount
    return () => {
      viewZones.forEach((zoneId) => {
        modifiedEditor.changeViewZones((accessor) => {
          accessor.removeZone(zoneId)
        })
      })
      editor.dispose()
    }
  }

  // Calculate height based on content
  const estimatedHeight = Math.min(Math.max(file.totalLines * 18, 300), 600)

  return (
    <div
      ref={containerRef}
      style={{
        marginBottom: '24px',
        border: '1px solid #ddd',
        borderRadius: '8px',
        overflow: 'hidden',
      }}
    >
      <div
        style={{
          background: '#f5f5f5',
          padding: '12px',
          borderBottom: '1px solid #ddd',
          fontFamily: 'monospace',
          fontSize: '14px',
        }}
      >
        {file.path}
        <span style={{ marginLeft: '12px', color: '#666' }}>
          ({file.hunks.length} hunks, {file.totalLines} lines)
        </span>
      </div>
      {isVisible ? (
        <DiffEditor
          height={estimatedHeight}
          original={file.oldContent}
          modified={file.newContent}
          language="java"
          options={{
            readOnly: true,
            minimap: { enabled: false },
            renderSideBySide: true,
            hideUnchangedRegions: { enabled: true },
            scrollBeyondLastLine: false,
            automaticLayout: true,
          }}
          onMount={handleEditorDidMount}
        />
      ) : (
        <div style={{ height: estimatedHeight, background: '#fafafa', display: 'flex', alignItems: 'center', justifyContent: 'center', color: '#999' }}>
          Loading...
        </div>
      )}
    </div>
  )
}

interface OptionAProps {
  files: FileDiff[]
  findings: Finding[]
}

export function OptionA({ files, findings }: OptionAProps) {
  return (
    <div style={{ padding: '24px', maxWidth: '1400px', margin: '0 auto' }}>
      <h2 style={{ marginBottom: '24px' }}>Option A: Monaco DiffEditor per File</h2>
      <p style={{ marginBottom: '24px', color: '#666' }}>
        {files.length} files, lazily mounted with IntersectionObserver, hideUnchangedRegions enabled, findings as view zones
      </p>
      {files.map((file, index) => {
        const fileFindings = findings.filter(f => f.fileIndex === index)
        return <LazyFileDiff key={file.path} file={file} findings={fileFindings} index={index} />
      })}
    </div>
  )
}
