/**
 * The colour tokens of UX §1.3 as data, for the code that cannot read CSS custom properties: Monaco's themes
 * (`src/monaco/theme.ts`) and the contrast test. `tokens.css` holds the same values for the stylesheets, and
 * `tokens.test.ts` keeps the two equal.
 */
export type ColourToken =
  | 'bg'
  | 'bg-subtle'
  | 'bg-inset'
  | 'bg-hover'
  | 'fg'
  | 'fg-muted'
  | 'fg-on-emphasis'
  | 'border'
  | 'border-muted'
  | 'accent'
  | 'accent-subtle'
  | 'accent-emphasis'
  | 'success'
  | 'success-subtle'
  | 'attention'
  | 'attention-subtle'
  | 'severe'
  | 'severe-subtle'
  | 'danger'
  | 'danger-subtle'
  | 'done'
  | 'done-subtle'
  | 'diff-add-bg'
  | 'diff-add-num'
  | 'diff-del-bg'
  | 'diff-del-num'
  | 'focus'
  | 'overlay-bg'
  | 'tooltip-bg'
  | 'tooltip-fg'
  | 'backdrop'
  | 'shadow'

export type Theme = 'light' | 'dark'

export const COLOURS: Record<Theme, Record<ColourToken, string>> = {
  light: {
    bg: '#ffffff',
    'bg-subtle': '#f6f8fa',
    'bg-inset': '#eff2f5',
    'bg-hover': '#eff2f5',
    fg: '#1f2328',
    'fg-muted': '#59636e',
    'fg-on-emphasis': '#ffffff',
    border: '#d1d9e0',
    'border-muted': '#d8dee4',
    accent: '#0969da',
    'accent-subtle': '#ddf4ff',
    'accent-emphasis': '#0969da',
    success: '#1a7f37',
    'success-subtle': '#dafbe1',
    attention: '#9a6700',
    'attention-subtle': '#fff8c5',
    severe: '#bc4c00',
    'severe-subtle': '#fff1e5',
    danger: '#d1242f',
    'danger-subtle': '#ffebe9',
    done: '#8250df',
    'done-subtle': '#fbefff',
    'diff-add-bg': '#dafbe1',
    'diff-add-num': '#aceebb',
    'diff-del-bg': '#ffebe9',
    'diff-del-num': '#ffcecb',
    focus: '#0969da',
    'overlay-bg': '#ffffff',
    'tooltip-bg': '#25292e',
    'tooltip-fg': '#ffffff',
    backdrop: '#1f232866',
    shadow: '#1f232826',
  },
  dark: {
    bg: '#0d1117',
    'bg-subtle': '#151b23',
    'bg-inset': '#010409',
    'bg-hover': '#262c36',
    fg: '#f0f6fc',
    'fg-muted': '#9198a1',
    'fg-on-emphasis': '#ffffff',
    border: '#3d444d',
    'border-muted': '#2a313c',
    accent: '#4493f8',
    'accent-subtle': '#388bfd26',
    'accent-emphasis': '#1f6feb',
    success: '#3fb950',
    'success-subtle': '#2ea04326',
    attention: '#d29922',
    'attention-subtle': '#bb800926',
    severe: '#db6d28',
    'severe-subtle': '#db6d281a',
    danger: '#f85149',
    'danger-subtle': '#f851491a',
    done: '#ab7df8',
    'done-subtle': '#ab7df81a',
    'diff-add-bg': '#2ea04326',
    'diff-add-num': '#3fb9504d',
    'diff-del-bg': '#f851491a',
    'diff-del-num': '#f851494d',
    focus: '#1f6feb',
    'overlay-bg': '#151b23',
    'tooltip-bg': '#3d444d',
    'tooltip-fg': '#f0f6fc',
    backdrop: '#010409b3',
    shadow: '#01040999',
  },
}

/** The tokens used for text, which must meet WCAG AA (4.5:1) on `--sk-bg` and `--sk-bg-subtle` (UX §1.3). */
export const TEXT_TOKENS: readonly ColourToken[] = [
  'fg',
  'fg-muted',
  'accent',
  'success',
  'attention',
  'severe',
  'danger',
  'done',
]
