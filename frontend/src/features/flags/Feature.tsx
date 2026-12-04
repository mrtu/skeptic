import type { ReactNode } from 'react'
import { useFeatures } from './useFeatures'

interface FeatureProps {
  name: string
  children: ReactNode
}

export function Feature({ name, children }: FeatureProps) {
  const { data: features } = useFeatures()

  if (!features || !features[name]) {
    return null
  }

  return <>{children}</>
}
