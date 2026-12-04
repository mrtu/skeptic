export interface Hunk {
  oldStart: number
  oldLines: number
  newStart: number
  newLines: number
  header: string
  lines: string[]
}

export interface FileDiff {
  path: string
  oldContent: string
  newContent: string
  hunks: Hunk[]
  totalLines: number
}

export interface Finding {
  id: string
  fileIndex: number
  line: number
  severity: 'B' | 'W' | 'S'
  message: string
}

export interface DiffData {
  files: FileDiff[]
  findings: Finding[]
}

const JAVA_KEYWORDS = [
  'public', 'private', 'protected', 'static', 'final', 'void', 'return',
  'class', 'interface', 'extends', 'implements', 'new', 'this', 'super',
]

const METHOD_NAMES = [
  'process', 'handle', 'validate', 'transform', 'execute', 'calculate',
  'update', 'delete', 'create', 'fetch', 'save', 'load', 'parse',
]

function generateJavaLine(lineNum: number, indent: number): string {
  const indentStr = '  '.repeat(indent)
  const roll = Math.random()

  if (roll < 0.1) {
    return `${indentStr}// Line ${lineNum} comment`
  } else if (roll < 0.2) {
    const keyword = JAVA_KEYWORDS[Math.floor(Math.random() * JAVA_KEYWORDS.length)]
    return `${indentStr}${keyword} String field${lineNum} = "value";`
  } else if (roll < 0.3) {
    const method = METHOD_NAMES[Math.floor(Math.random() * METHOD_NAMES.length)]
    return `${indentStr}public void ${method}${lineNum}() {`
  } else if (roll < 0.4) {
    return `${indentStr}}`
  } else {
    return `${indentStr}logger.info("Processing line ${lineNum}");`
  }
}

function generateJavaClass(fileName: string, lines: number): string {
  const className = fileName.replace('.java', '').split('/').pop()!
  const result: string[] = [
    `package com.example.skeptic.test;`,
    ``,
    `import java.util.*;`,
    `import org.slf4j.Logger;`,
    `import org.slf4j.LoggerFactory;`,
    ``,
    `public class ${className} {`,
    `  private static final Logger logger = LoggerFactory.getLogger(${className}.class);`,
    ``,
  ]

  for (let i = 10; i < lines - 1; i++) {
    result.push(generateJavaLine(i, 1))
  }

  result.push('}')
  return result.join('\n')
}

function createHunk(
  oldStart: number,
  newStart: number,
  oldLines: string[],
  newLines: string[],
  changeSize: number
): Hunk {
  const hunkLines: string[] = []
  const contextBefore = 3
  const contextAfter = 3

  // Context before
  for (let i = Math.max(0, oldStart - contextBefore); i < oldStart; i++) {
    hunkLines.push(` ${oldLines[i]}`)
  }

  // Changed lines
  for (let i = 0; i < changeSize; i++) {
    if (oldStart + i < oldLines.length) {
      hunkLines.push(`-${oldLines[oldStart + i]}`)
    }
    if (newStart + i < newLines.length) {
      hunkLines.push(`+${newLines[newStart + i]}`)
    }
  }

  // Context after
  for (let i = oldStart + changeSize; i < Math.min(oldLines.length, oldStart + changeSize + contextAfter); i++) {
    hunkLines.push(` ${oldLines[i]}`)
  }

  return {
    oldStart: oldStart - contextBefore,
    oldLines: changeSize + contextBefore + contextAfter,
    newStart: newStart - contextBefore,
    newLines: changeSize + contextBefore + contextAfter,
    header: `@@ -${oldStart - contextBefore},${changeSize + contextBefore + contextAfter} +${newStart - contextBefore},${changeSize + contextBefore + contextAfter} @@`,
    lines: hunkLines,
  }
}

export function generateSyntheticDiff(): DiffData {
  const files: FileDiff[] = []
  const findings: Finding[] = []

  // Generate 40 files with varying sizes
  const fileSizes = [
    // 10 small files (50-200 lines)
    ...Array(10).fill(null).map(() => Math.floor(Math.random() * 150) + 50),
    // 20 medium files (200-800 lines)
    ...Array(20).fill(null).map(() => Math.floor(Math.random() * 600) + 200),
    // 7 large files (800-1500 lines)
    ...Array(7).fill(null).map(() => Math.floor(Math.random() * 700) + 800),
    // 3 very large files (2000-2500 lines)
    ...Array(3).fill(null).map(() => Math.floor(Math.random() * 500) + 2000),
  ]

  fileSizes.forEach((totalLines, fileIndex) => {
    const fileName = `src/main/java/com/example/module${Math.floor(fileIndex / 5)}/Class${fileIndex}.java`
    const oldContent = generateJavaClass(fileName, totalLines)
    const oldLines = oldContent.split('\n')

    // Create modified version
    const newLines = [...oldLines]
    const numHunks = Math.floor(Math.random() * 20) + 1 // 1-20 hunks
    const hunks: Hunk[] = []

    for (let h = 0; h < numHunks; h++) {
      const changeStart = Math.floor(Math.random() * (totalLines - 20)) + 10
      const changeSize = Math.floor(Math.random() * 10) + 1

      // Modify lines
      for (let i = 0; i < changeSize; i++) {
        if (changeStart + i < newLines.length) {
          newLines[changeStart + i] = newLines[changeStart + i].replace(/line \d+/i, `line ${changeStart + i} MODIFIED`)
        }
      }

      hunks.push(createHunk(changeStart, changeStart, oldLines, newLines, changeSize))
    }

    files.push({
      path: fileName,
      oldContent,
      newContent: newLines.join('\n'),
      hunks,
      totalLines,
    })
  })

  // Generate ~30 findings across files
  const severities: Array<'B' | 'W' | 'S'> = ['B', 'W', 'S']
  for (let i = 0; i < 30; i++) {
    const fileIndex = Math.floor(Math.random() * files.length)
    const file = files[fileIndex]
    const line = Math.floor(Math.random() * file.totalLines)

    findings.push({
      id: `F${i + 1}`,
      fileIndex,
      line,
      severity: severities[Math.floor(Math.random() * severities.length)],
      message: `Finding ${i + 1}: Potential issue detected at line ${line}`,
    })
  }

  return { files, findings }
}
