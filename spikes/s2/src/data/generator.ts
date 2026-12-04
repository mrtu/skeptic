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

  // Generate ~40 files to reach ~5000 changed lines total (avg ~125 changed per file)
  const fileSizes = [
    // 10 small files (100-300 lines total)
    ...Array(10).fill(null).map(() => Math.floor(Math.random() * 200) + 100),
    // 20 medium files (300-600 lines total)
    ...Array(20).fill(null).map(() => Math.floor(Math.random() * 300) + 300),
    // 7 large files (600-1000 lines total)
    ...Array(7).fill(null).map(() => Math.floor(Math.random() * 400) + 600),
    // 3 very large files (1000-1500 lines total)
    ...Array(3).fill(null).map(() => Math.floor(Math.random() * 500) + 1000),
  ]

  let totalChangedLines = 0
  const targetChangedLines = 5000

  fileSizes.forEach((totalLines, fileIndex) => {
    const fileName = `src/main/java/com/example/module${Math.floor(fileIndex / 10)}/Class${fileIndex}.java`
    const oldContent = generateJavaClass(fileName, totalLines)
    const oldLines = oldContent.split('\n')

    // Create modified version
    const newLines = [...oldLines]

    // Calculate how many changed lines this file should have
    // Aim for ~62 changed lines per file on average, with some variation
    const remainingFiles = fileSizes.length - fileIndex
    const remainingLines = targetChangedLines - totalChangedLines
    const targetForFile = Math.max(10, Math.min(
      Math.floor(remainingLines / remainingFiles) + Math.floor(Math.random() * 40) - 20,
      totalLines - 20
    ))

    // Distribute changes across multiple hunks
    const numHunks = Math.max(1, Math.min(
      Math.floor(Math.random() * 15) + 1,
      Math.floor(targetForFile / 3)
    ))

    const hunks: Hunk[] = []
    let fileChangedLines = 0

    for (let h = 0; h < numHunks; h++) {
      const changeStart = Math.floor(Math.random() * (totalLines - 20)) + 10
      const remainingForFile = targetForFile - fileChangedLines
      const changeSize = Math.max(1, Math.min(
        Math.floor(remainingForFile / (numHunks - h)) + Math.floor(Math.random() * 10) - 5,
        Math.floor(Math.random() * 15) + 1
      ))

      // Modify lines
      for (let i = 0; i < changeSize; i++) {
        if (changeStart + i < newLines.length) {
          newLines[changeStart + i] = newLines[changeStart + i].replace(/line \d+/i, `line ${changeStart + i} MODIFIED`)
        }
      }

      hunks.push(createHunk(changeStart, changeStart, oldLines, newLines, changeSize))
      fileChangedLines += changeSize
    }

    totalChangedLines += fileChangedLines

    files.push({
      path: fileName,
      oldContent,
      newContent: newLines.join('\n'),
      hunks,
      totalLines,
    })
  })

  // Generate ~50 findings across files (more findings for larger diff)
  const severities: Array<'B' | 'W' | 'S'> = ['B', 'W', 'S']
  for (let i = 0; i < 50; i++) {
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

  console.log(`Generated ${files.length} files with ${totalChangedLines} total changed lines`)

  return { files, findings }
}
