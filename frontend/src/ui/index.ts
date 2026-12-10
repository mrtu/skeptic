// The shared UI primitives (UX §1, §2). Features import from here, never from the files or from Radix or Octicons.
export {
  Badge,
  CountChips,
  describeCounts,
  formatCost,
  FreshnessBadge,
  JobStatusBadge,
  jobStatusLabel,
  SEVERITIES,
  SEVERITY_TONES,
  SeverityBadge,
  severityLabel,
  VerdictBadge,
  type BadgeGlyph,
  type BadgeProps,
  type BadgeTone,
  type CountChipsProps,
  type Freshness,
  type FreshnessBadgeProps,
  type JobStatus,
  type RunningProgress,
  type Severity,
  type SeverityCounts,
  type VerdictBadgeProps,
  type VerdictKind,
} from './Badge'
export {
  Button,
  buttonClass,
  IconButton,
  type ButtonProps,
  type ButtonSize,
  type ButtonVariant,
  type IconButtonProps,
} from './Button'
export { Dialog, type DialogProps } from './Dialog'
export { EmptyState, type EmptyStateProps } from './EmptyState'
export { ExternalLink, type ExternalLinkProps } from './ExternalLink'
export { Icon, ICON_NAMES, type IconName, type IconProps } from './Icon'
export { Kbd } from './Kbd'
export { commitUrl, parsePrReference, pullUrl, safeHttpsUrl, useGithubUrl, useMeta } from './links'
export { PrJump } from './PrJump'
export {
  formatAbsolute,
  formatRelative,
  RelativeTime,
  type RelativeTimeProps,
} from './RelativeTime'
export { Sha, type ShaProps } from './Sha'
export { ShortcutHelp } from './ShortcutHelp'
export {
  describeKeys,
  GLOBAL_SCOPE,
  isTextTarget,
  normaliseKeys,
  ShortcutConflictError,
  ShortcutRegistry,
  ShortcutRegistryContext,
  shortcuts,
  splitKeys,
  useShortcut,
  useShortcutList,
  type ShortcutEntry,
  type ShortcutOptions,
} from './shortcuts'
export {
  authorshipOf,
  EditedMark,
  HumanMark,
  OriginMark,
  SkepticMark,
  type AgentDetail,
  type Authorship,
  type Origin,
} from './SkepticMark'
export { SplitButton, type SplitButtonItem, type SplitButtonProps } from './SplitButton'
export { Tabs, type TabItem, type TabsProps } from './Tabs'
export {
  currentTheme,
  currentThemeChoice,
  cycleThemeChoice,
  initTheme,
  onThemeChange,
  readThemeChoice,
  resolveTheme,
  setThemeChoice,
  THEME_CHOICES,
  THEME_LABELS,
  useTheme,
  type ResolvedTheme,
  type ThemeChoice,
} from './theme'
export { ThemeMenu } from './ThemeMenu'
export { Tooltip, TOOLTIP_DELAY_MS, TooltipProvider, type TooltipProps } from './Tooltip'
