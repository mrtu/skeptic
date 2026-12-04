import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../../api/client'

export function useFeatures() {
  return useQuery({
    queryKey: ['meta'],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/meta')
      if (error) throw new Error('Failed to fetch features')
      return data?.features ?? {}
    },
  })
}
