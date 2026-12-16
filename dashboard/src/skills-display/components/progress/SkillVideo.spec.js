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
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, reactive } from 'vue'
import SkillVideo from './SkillVideo.vue'

const mocks = vi.hoisted(() => ({
  getVideoCaptions: vi.fn(),
  getVideoTranscript: vi.fn(),
  reportSkill: vi.fn(),
  polite: vi.fn(),
  videoPlayerMountCount: 0,
}))

const attributes = reactive({
  projectId: 'proj1',
  skillDisplayName: 'Skill',
  skillDisplayNameLower: 'skill',
  pointDisplayNameLower: 'point',
  pointDisplayNamePlural: 'Points',
})

const MockVideoPlayer = defineComponent({
  name: 'VideoPlayer',
  props: {
    videoPlayerId: String,
    options: Object,
    storeAndRecoverSizeFromStorage: Boolean,
  },
  setup() {
    mocks.videoPlayerMountCount += 1
    return {}
  },
  template: '<div data-cy="mockVideoPlayer" :data-captions-url="options?.captionsUrl || \'\'"></div>',
})

vi.mock('@/skills-display/services/UseSkillsDisplayService.js', () => ({
  useSkillsDisplayService: () => ({
    getVideoCaptions: mocks.getVideoCaptions,
    getVideoTranscript: mocks.getVideoTranscript,
    reportSkill: mocks.reportSkill,
  }),
}))

vi.mock('@/skills-display/stores/UseSkillsDisplayAttributesState.js', () => ({
  useSkillsDisplayAttributesState: () => attributes,
}))

vi.mock('@/common-components/utilities/UseSkillsAnnouncer.js', () => ({
  useSkillsAnnouncer: () => ({ polite: mocks.polite }),
}))

const makeSkill = (overrides = {}) => ({
  projectId: 'proj1',
  skillId: 'skill1',
  skill: 'Test Skill',
  points: 0,
  totalPoints: 100,
  pointIncrement: 100,
  readOnly: false,
  crossProject: false,
  isMotivationalSkill: false,
  meta: { inProgress: false },
  selfReporting: { enabled: false, type: null },
  videoSummary: {
    videoUrl: '/static/videos/sample.mp4',
    videoType: 'video/mp4',
    hasCaptions: true,
    hasTranscript: false,
    allowDownloads: false,
  },
  ...overrides,
})

const mountSkillVideo = (props = {}) => mount(SkillVideo, {
  props: {
    skill: makeSkill(),
    isLocked: false,
    videoCollapsedByDefault: false,
    ...props,
  },
  global: {
    stubs: {
      Message: { template: '<div><slot name="container" /><slot /></div>' },
      Card: { template: '<div><slot name="title" /><slot name="content" /></div>' },
      Checkbox: true,
      Tag: { template: '<span><slot /></span>' },
      SkillsButton: true,
      SkillsOverlay: { template: '<div><slot /></div>' },
      VideoPlayer: MockVideoPlayer,
    },
  },
})

describe('SkillVideo non-blocking captions loading (#4156)', () => {
  let wrapper
  let originalCreateObjectURL
  let originalRevokeObjectURL
  let createdUrls

  beforeEach(() => {
    vi.clearAllMocks()
    mocks.videoPlayerMountCount = 0
    attributes.projectId = 'proj1'
    createdUrls = []
    originalCreateObjectURL = URL.createObjectURL
    originalRevokeObjectURL = URL.revokeObjectURL
    URL.createObjectURL = vi.fn(() => {
      const url = `blob:captions-${createdUrls.length + 1}`
      createdUrls.push(url)
      return url
    })
    URL.revokeObjectURL = vi.fn()
  })

  afterEach(() => {
    wrapper?.unmount()
    wrapper = null
    URL.createObjectURL = originalCreateObjectURL
    URL.revokeObjectURL = originalRevokeObjectURL
  })

  it('mounts VideoPlayer immediately while captions are pending and attaches captions on arrival without remounting', async () => {
    let resolveCaptions
    mocks.getVideoCaptions.mockReturnValue(new Promise((resolve) => {
      resolveCaptions = resolve
    }))

    wrapper = mountSkillVideo()
    await flushPromises()

    const player = wrapper.get('[data-cy="mockVideoPlayer"]')
    expect(player.attributes('data-captions-url')).toBe('')
    expect(mocks.videoPlayerMountCount).toBe(1)

    resolveCaptions('WEBVTT\n\n00:00:00.000 --> 00:00:02.000\nHello captions')
    await flushPromises()

    expect(wrapper.get('[data-cy="mockVideoPlayer"]').attributes('data-captions-url')).toBe('blob:captions-1')
    expect(mocks.videoPlayerMountCount).toBe(1)
  })

  it('keeps VideoPlayer mounted when captions request fails or returns empty text', async () => {
    mocks.getVideoCaptions.mockRejectedValueOnce(new Error('timeout'))

    wrapper = mountSkillVideo()
    await flushPromises()

    expect(wrapper.get('[data-cy="mockVideoPlayer"]').attributes('data-captions-url')).toBe('')
    expect(mocks.videoPlayerMountCount).toBe(1)

    wrapper.unmount()
    mocks.videoPlayerMountCount = 0
    mocks.getVideoCaptions.mockResolvedValueOnce('   ')

    wrapper = mountSkillVideo()
    await flushPromises()

    expect(wrapper.get('[data-cy="mockVideoPlayer"]').attributes('data-captions-url')).toBe('')
    expect(URL.createObjectURL).not.toHaveBeenCalled()
    expect(mocks.videoPlayerMountCount).toBe(1)
  })

  it('aborts in-flight captions request and ignores late responses when skill changes', async () => {
    let firstSignal
    let resolveFirst
    mocks.getVideoCaptions
      .mockImplementationOnce((skillId, crossProjectId, signal) => {
        firstSignal = signal
        return new Promise((resolve) => {
          resolveFirst = resolve
        })
      })
      .mockResolvedValueOnce('WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nSecond skill captions')

    wrapper = mountSkillVideo()
    await flushPromises()

    expect(firstSignal.aborted).toBe(false)
    await wrapper.setProps({ skill: makeSkill({ skillId: 'skill2' }) })
    await flushPromises()

    expect(firstSignal.aborted).toBe(true)
    expect(wrapper.get('[data-cy="mockVideoPlayer"]').attributes('data-captions-url')).toBe('blob:captions-1')

    resolveFirst('WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nStale captions')
    await flushPromises()

    expect(wrapper.get('[data-cy="mockVideoPlayer"]').attributes('data-captions-url')).toBe('blob:captions-1')
    expect(URL.createObjectURL).toHaveBeenCalledTimes(1)
  })
})
