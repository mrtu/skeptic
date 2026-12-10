import {
  AlertIcon,
  ArrowLeftIcon,
  ArrowRightIcon,
  BlockedIcon,
  BugIcon,
  CheckCircleIcon,
  CheckIcon,
  ChevronDownIcon,
  ChevronRightIcon,
  CircleIcon,
  CircleSlashIcon,
  ClockIcon,
  CodeIcon,
  CommentDiscussionIcon,
  CommentIcon,
  CopyIcon,
  CpuIcon,
  CreditCardIcon,
  DeviceDesktopIcon,
  DotFillIcon,
  EyeIcon,
  FileDirectoryIcon,
  FileIcon,
  FilterIcon,
  GearIcon,
  GitBranchIcon,
  GitCommitIcon,
  GitPullRequestIcon,
  HistoryIcon,
  HourglassIcon,
  InfoIcon,
  IterationsIcon,
  KebabHorizontalIcon,
  LightBulbIcon,
  LinkExternalIcon,
  ListUnorderedIcon,
  MoonIcon,
  PencilIcon,
  PersonIcon,
  PlayIcon,
  PlusIcon,
  QuestionIcon,
  SearchIcon,
  ShieldIcon,
  SidebarCollapseIcon,
  SidebarExpandIcon,
  SkipIcon,
  StopIcon,
  SunIcon,
  SyncIcon,
  TerminalIcon,
  ToolsIcon,
  TrashIcon,
  WorkflowIcon,
  XCircleIcon,
  XIcon,
} from '@primer/octicons-react'

/**
 * The Octicons the app uses, by name (UX §2.2). Imported one by one so the bundle carries only these. Add an entry
 * here rather than importing an Octicon in a feature, so every icon goes through `Icon`'s labelling rule.
 */
const ICONS = {
  alert: AlertIcon,
  'arrow-left': ArrowLeftIcon,
  'arrow-right': ArrowRightIcon,
  blocked: BlockedIcon,
  bug: BugIcon,
  check: CheckIcon,
  'check-circle': CheckCircleIcon,
  'chevron-down': ChevronDownIcon,
  'chevron-right': ChevronRightIcon,
  circle: CircleIcon,
  'circle-slash': CircleSlashIcon,
  clock: ClockIcon,
  code: CodeIcon,
  comment: CommentIcon,
  'comment-discussion': CommentDiscussionIcon,
  commit: GitCommitIcon,
  copy: CopyIcon,
  cpu: CpuIcon,
  cost: CreditCardIcon,
  'device-desktop': DeviceDesktopIcon,
  dot: DotFillIcon,
  eye: EyeIcon,
  file: FileIcon,
  folder: FileDirectoryIcon,
  filter: FilterIcon,
  gear: GearIcon,
  branch: GitBranchIcon,
  'pull-request': GitPullRequestIcon,
  history: HistoryIcon,
  hourglass: HourglassIcon,
  info: InfoIcon,
  iterations: IterationsIcon,
  kebab: KebabHorizontalIcon,
  'light-bulb': LightBulbIcon,
  'link-external': LinkExternalIcon,
  list: ListUnorderedIcon,
  moon: MoonIcon,
  pencil: PencilIcon,
  person: PersonIcon,
  play: PlayIcon,
  plus: PlusIcon,
  question: QuestionIcon,
  search: SearchIcon,
  shield: ShieldIcon,
  'sidebar-collapse': SidebarCollapseIcon,
  'sidebar-expand': SidebarExpandIcon,
  skip: SkipIcon,
  stop: StopIcon,
  sun: SunIcon,
  sync: SyncIcon,
  terminal: TerminalIcon,
  tools: ToolsIcon,
  trash: TrashIcon,
  workflow: WorkflowIcon,
  x: XIcon,
  'x-circle': XCircleIcon,
}

export type IconName = keyof typeof ICONS

export const ICON_NAMES = Object.keys(ICONS) as IconName[]

export interface IconProps {
  name: IconName
  /** Makes the icon an image with this accessible name. Without it the icon is decoration, hidden from readers. */
  label?: string
  /** 16 by default, 12 in dense chips. */
  size?: number
  className?: string
}

/** An Octicon by name, in `currentColor`. `aria-hidden` unless labelled. */
export function Icon({ name, label, size = 16, className }: IconProps) {
  const Glyph = ICONS[name]
  return (
    <Glyph
      size={size}
      aria-label={label}
      aria-hidden={label ? undefined : true}
      className={className ? `sk-icon ${className}` : 'sk-icon'}
    />
  )
}
