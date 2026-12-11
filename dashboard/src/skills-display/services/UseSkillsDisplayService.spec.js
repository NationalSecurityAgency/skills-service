/*
 * Copyright 2026 SkillTree
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import axios from 'axios'
import { useSkillsDisplayService } from './UseSkillsDisplayService.js'

const { attributes } = vi.hoisted(() => ({ attributes: { serviceUrl: '/skilltree', projectId: 'viewingProject' } }))
vi.mock('axios', () => ({ default: { get: vi.fn() } }))
vi.mock('vue-router', () => ({ useRoute: () => ({ params: {} }) }))
vi.mock('@/skills-display/stores/UseSkillsDisplayAttributesState.js', () => ({ useSkillsDisplayAttributesState: () => attributes }))
vi.mock('@/common-components/stores/UseAppConfig.js', () => ({ useAppConfig: () => ({}) }))

describe('skills display media source routing', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    axios.get.mockResolvedValue({ data: 'source transcript' })
  })

  it('keeps local transcripts in the viewing project', async () => {
    const service = useSkillsDisplayService()
    expect(await service.getVideoTranscript('skill1')).toBe('source transcript')
    expect(axios.get).toHaveBeenCalledWith('/skilltree/api/projects/viewingProject/skills/skill1/videoTranscript')
  })

  it('uses the guarded cross-project transcript endpoint and encodes identifiers', async () => {
    const service = useSkillsDisplayService()
    await service.getVideoTranscript('skill/21', 'source/project')
    expect(axios.get).toHaveBeenCalledWith('/skilltree/api/projects/viewingProject/projects/source%2Fproject/skills/skill%2F21/videoTranscript')
  })

  it('fetches shared captions as text through the authenticated client', async () => {
    const service = useSkillsDisplayService()
    const { signal } = new AbortController()
    const captions = 'WEBVTT\n\n00:00.000 --> 00:01.000\nSource captions'
    axios.get.mockResolvedValueOnce({ data: captions })

    expect(await service.getVideoCaptions('skill/21', 'source/project', signal)).toBe(captions)
    expect(axios.get).toHaveBeenCalledWith(
      '/skilltree/api/projects/viewingProject/projects/source%2Fproject/skills/skill%2F21/videoCaptions',
      expect.objectContaining({ signal, responseType: 'text', handleError: false }),
    )
  })
})

it('requests learning-path details without badge member skills', async () => {
  const learningPath = { dependencies: [], nextItems: [] }
  axios.get.mockResolvedValueOnce({ data: learningPath })

  expect(await useSkillsDisplayService().getSkillLearningPath('skill/21', 'sourceProject')).toEqual(learningPath)
  expect(axios.get).toHaveBeenLastCalledWith(
    '/skilltree/api/projects/viewingProject/skills/skill%2F21/learningPath',
    { params: expect.objectContaining({ crossProjectId: 'sourceProject', includeBadgeSkills: false }) },
  )
})
