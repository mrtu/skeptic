import { Editor } from '@monaco-editor/react'
import { createFileRoute } from '@tanstack/react-router'

const exampleCode = `// Monaco editor test
public class Example {
  public static void main(String[] args) {
    System.out.println("Hello from Monaco");
  }
}`

export const Route = createFileRoute('/dev/monaco')({
  component: () => (
    <div>
      <h1>Monaco Editor Test</h1>
      <div style={{ height: '400px', border: '1px solid #ccc' }}>
        <Editor
          height="100%"
          defaultLanguage="java"
          defaultValue={exampleCode}
          options={{ readOnly: true, minimap: { enabled: false } }}
        />
      </div>
    </div>
  ),
})
