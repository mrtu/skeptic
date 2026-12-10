import type { CSSProperties } from 'react'
import type { components } from '../../api/schema'
import { Tooltip } from '../../ui'
import { formatDuration } from './format'

type StageResult = components['schemas']['StageResult']

const STATUS_WORDS: Record<StageResult['status'], string> = {
  pending: 'waiting',
  running: 'running',
  succeeded: 'succeeded',
  failed: 'failed',
  skipped: 'skipped',
}

/** Where each stage sits on the run, as shares of the whole: stages run one after another. */
export function stageGeometry(stages: readonly StageResult[]): { start: number; width: number }[] {
  const total = stages.reduce((sum, s) => sum + Math.max(0, s.durationMs ?? 0), 0)
  let at = 0
  return stages.map((s) => {
    const duration = Math.max(0, s.durationMs ?? 0)
    const share = total > 0 ? duration / total : 0
    const geometry = { start: at, width: share }
    at += share
    return geometry
  })
}

function describe(stage: StageResult, start: number): string {
  const parts = [`${stage.stage}: ${STATUS_WORDS[stage.status]}`]
  if (stage.durationMs !== undefined) parts.push(`in ${formatDuration(stage.durationMs)}`)
  if (start > 0 || stage.durationMs !== undefined) {
    parts.push(`from ${formatDuration(start)} into the run`)
  }
  return parts.join(' ')
}

/**
 * The job's stages as a timeline (UX §1.1 Jobs, P6): a row per stage, its bar placed and sized by its duration
 * against the whole run, a failed stage in danger, its error as text below.
 */
export function StageTimeline({ stages }: { stages: readonly StageResult[] }) {
  const geometry = stageGeometry(stages)
  let elapsed = 0
  return (
    <ol className="sk-stages" aria-label="Stages">
      {stages.map((stage, i) => {
        const start = elapsed
        elapsed += Math.max(0, stage.durationMs ?? 0)
        const { start: left, width } = geometry[i]
        // Computed geometry only: the bar's place and size, as CSS variables (UX §2)
        const style = {
          '--sk-stage-start': `${(left * 100).toFixed(3)}%`,
          '--sk-stage-width': `${(width * 100).toFixed(3)}%`,
        } as CSSProperties
        const tooltip = describe(stage, start)
        return (
          <li key={`${stage.stage}-${i}`} className="sk-stage" data-status={stage.status}>
            <span className="sk-stage-name">{stage.stage}</span>
            <Tooltip content={tooltip}>
              <span className="sk-stage-track" tabIndex={0} role="img" aria-label={tooltip}>
                <span className="sk-stage-bar" style={style} />
              </span>
            </Tooltip>
            <span className="sk-stage-duration sk-num">
              {stage.durationMs !== undefined
                ? formatDuration(stage.durationMs)
                : STATUS_WORDS[stage.status]}
            </span>
            {stage.error && <p className="sk-stage-error">{stage.error}</p>}
          </li>
        )
      })}
    </ol>
  )
}
