// The code locator (docs/design/code-refs-and-annotations.md §2): one ref type, one label, one resolver, one link
export {
  anchorRef,
  anchoringOf,
  buildCodeRef,
  formatCodeRef,
  parseCodeRef,
  sameRef,
  type Anchoring,
  type CodeRef,
  type CodeRefFields,
  type LineRange,
  type Side,
} from './codeRef'
export { linesText, refCommit, refLabel, refPlace } from './label'
export {
  codeScreenHref,
  destinationOf,
  pageResolutions,
  resolveRef,
  workspaceHref,
  type Declaration,
  type Destination,
  type RefState,
  type Resolution,
} from './resolve'
export {
  CodeRefResolverContext,
  fetchDeclaration,
  useCodeRefResolver,
  useFallbackResolver,
  useRefAt,
  lookUp,
  cachedDeclarations,
  type CodeRefResolver,
  type OpenOptions,
} from './resolver'
export {
  useWorkspaceRefResolver,
  type RefNoticeState,
  type WorkspaceRefActions,
} from './useWorkspaceRefResolver'
export { CodeRefLink, STATE_LABEL, type CodeRefLinkProps } from './CodeRefLink'
export { RefNotice } from './RefNotice'
export { linesRef, usePrCommits, type PrCommits } from './prCommits'
