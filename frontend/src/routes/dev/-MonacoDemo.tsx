import { Editor } from '@monaco-editor/react'
import '../../monaco/setup'

const exampleCode = `// Monaco editor test
public class Example {
  public static void main(String[] args) {
    System.out.println("Hello from Monaco");
  }
}`

/** The editor of the Monaco test page. A lazy chunk, so Monaco stays out of the entry bundle. */
export default function MonacoDemo() {
  return (
    <div style={{ height: '400px', border: '1px solid #ccc' }}>
      <Editor
        height="100%"
        defaultLanguage="java"
        defaultValue={exampleCode}
        options={{ readOnly: true, minimap: { enabled: false } }}
      />
    </div>
  )
}
