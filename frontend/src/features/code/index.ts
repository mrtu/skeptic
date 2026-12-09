// The code feature's public face. Nothing here loads Monaco: the editors and `monaco/navigation` are lazy chunks.
export { CodeScreen, type CodeScreenProps } from './components/CodeScreen'
export {
  SymbolPanel,
  type PanelFocus,
  type PanelSection,
  type SymbolPanelProps,
} from './components/SymbolPanel'
export { TrailBar, type TrailBarProps } from './components/TrailBar'
export { codeHref, lineHash, parseCodePath, parseLineHash, trailHref } from './location'
export { FOLLOW_MS, useFollow } from './useFollow'
export { Trail, trail, useTrail, type TrailEntry, type TrailSnapshot } from './trail'
export type { CodeLocation, CodePosition } from './types'

/**
 * Adds code navigation to any Monaco editor, such as a side of the PR diff editor. Loads Monaco's navigation
 * module on first use. See `monaco/navigation.ts` for the options.
 */
export const loadCodeNavigation = () => import('./monaco/navigation')

/** `attachDiffNavigation` for the PR diff editor: the head on the modified side, the merge-base on the original. */
export const loadDiffNavigation = () => import('./monaco/diff')
