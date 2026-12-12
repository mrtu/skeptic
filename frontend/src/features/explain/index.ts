// Explain mode (UI-9, docs/design/explain-mode.md): the PR read through its impacted flows. This module is the light
// part, loaded with the PR page: the way in, the tab and its shortcut. The screen itself is a lazy chunk
export {
  EXPLAIN_FLAG,
  EXPLAIN_KEY,
  EXPLAIN_TAB,
  useExplainWorkspace,
  type ExplainWorkspace,
} from './useExplainWorkspace'
