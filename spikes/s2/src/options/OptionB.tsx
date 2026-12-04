import { useState, useEffect } from 'react'
import { DiffEditor } from '@monaco-editor/react'
import type { editor as MonacoEditor } from 'monaco-editor'
import type { FileDiff, Finding, Hunk } from '../data/generator'

interface LightweightHunkProps {
  hunk: Hunk
  findings: Finding[]
  fileIndex: number
  onClick: () => void
}

function LightweightHunk({ hunk, findings, fileIndex, onClick }: LightweightHunkProps) {
  return (
    <div
      style={{
        fontFamily: 'monospace',
        fontSize: '13px',
        marginBottom: '16px',
        cursor: 'pointer',
        border: '1px solid #e0e0e0',
        borderRadius: '4px',
        overflow: 'hidden',
      }}
      onClick={onClick}
    >
      <div
        style={{
          background: '#f8f8f8',
          padding: '4px 8px',
          color: '#666',
          borderBottom: '1px solid #e0e0e0',
        }}
      >
        {hunk.header}
      </div>
      <div>
        {hunk.lines.map((line, i) => {
          const lineNum = hunk.newStart + i
          const finding = findings.find(f => f.fileIndex === fileIndex && f.line === lineNum)

          return (
            <div key={i}>
              <div
                style={{
                  background: line.startsWith('+') ? '#e6ffed' : line.startsWith('-') ? '#ffeef0' : '#fff',
                  padding: '0 8px',
                  borderLeft: line.startsWith('+') ? '3px solid #28a745' : line.startsWith('-') ? '3px solid #d73a49' : '3px solid transparent',
                }}
              >
                <span style={{ color: '#888', marginRight: '12px', userSelect: 'none' }}>
                  {lineNum}
                </span>
                {line}
              </div>
              {finding && (
                <div
                  style={{
                    background: finding.severity === 'B' ? '#fee' : finding.severity === 'W' ? '#ffa' : '#ffe',
                    padding: '8px',
                    margin: '4px 8px',
                    border: '1px solid #ccc',
                    borderRadius: '4px',
                    fontSize: '12px',
                  }}
                >
                  <strong>{finding.severity}{finding.id}</strong>: {finding.message}
                </div>
              )}
            </div>
          )
        })}
      </div>
    </div>
  )
}

interface LightweightFileDiffProps {
  file: FileDiff
  findings: Finding[]
  index: number
  onExpand: () => void
  isExpanded: boolean
}

function LightweightFileDiff({ file, findings, index, onExpand, isExpanded }: LightweightFileDiffProps) {
  const fileFindings = findings.filter(f => f.fileIndex === index)

  return (
    <div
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
          cursor: 'pointer',
        }}
        onClick={onExpand}
      >
        {file.path}
        <span style={{ marginLeft: '12px', color: '#666' }}>
          ({file.hunks.length} hunks, {file.totalLines} lines)
        </span>
        {isExpanded && <span style={{ float: 'right', color: '#28a745' }}>★ Focused</span>}
      </div>
      {isExpanded ? (
        <div style={{ padding: '12px' }}>
          <div style={{ marginBottom: '12px' }}>
            <button
              onClick={onExpand}
              style={{
                padding: '8px 16px',
                background: '#fff',
                border: '1px solid #ddd',
                borderRadius: '4px',
                cursor: 'pointer',
              }}
            >
              Show Monaco Editor
            </button>
          </div>
          <DiffEditor
            height={Math.min(file.totalLines * 18, 600)}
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
            onMount={(editor: MonacoEditor.IStandaloneDiffEditor) => {
              const modifiedEditor = editor.getModifiedEditor()
              fileFindings.forEach((finding) => {
                modifiedEditor.changeViewZones((accessor) => {
                  const domNode = document.createElement('div')
                  domNode.style.background = finding.severity === 'B' ? '#fee' : finding.severity === 'W' ? '#ffa' : '#ffe'
                  domNode.style.padding = '8px'
                  domNode.style.border = '1px solid #ccc'
                  domNode.style.borderRadius = '4px'
                  domNode.style.margin = '4px 0'
                  domNode.innerHTML = `<strong>${finding.severity}${finding.id}</strong>: ${finding.message}`

                  accessor.addZone({
                    afterLineNumber: finding.line,
                    heightInPx: 40,
                    domNode,
                  })
                })
              })
            }}
          />
        </div>
      ) : (
        <div style={{ padding: '12px' }}>
          {file.hunks.slice(0, 3).map((hunk, i) => (
            <LightweightHunk key={i} hunk={hunk} findings={findings} fileIndex={index} onClick={onExpand} />
          ))}
          {file.hunks.length > 3 && (
            <div style={{ padding: '12px', textAlign: 'center', color: '#666', cursor: 'pointer' }} onClick={onExpand}>
              ... {file.hunks.length - 3} more hunks (click to expand)
            </div>
          )}
        </div>
      )}
    </div>
  )
}

interface OptionBProps {
  files: FileDiff[]
  findings: Finding[]
}

export function OptionB({ files, findings }: OptionBProps) {
  const [expandedFileIndex, setExpandedFileIndex] = useState<number | null>(null)

  const toggleExpand = (index: number) => {
    setExpandedFileIndex(expandedFileIndex === index ? null : index)
  }

  return (
    <div style={{ padding: '24px', maxWidth: '1400px', margin: '0 auto' }}>
      <h2 style={{ marginBottom: '24px' }}>Option B: Lightweight Stacked Diff</h2>
      <p style={{ marginBottom: '24px', color: '#666' }}>
        {files.length} files, lightweight hunk rendering with Monaco only for focused file
      </p>
      {files.map((file, index) => (
        <LightweightFileDiff
          key={file.path}
          file={file}
          findings={findings}
          index={index}
          onExpand={() => toggleExpand(index)}
          isExpanded={expandedFileIndex === index}
        />
      ))}
    </div>
  )
}
