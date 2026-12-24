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
import { nextTick } from 'vue'
import VideoPlayer from './VideoPlayer.vue'

const mocks = vi.hoisted(() => ({
  readyCallback: null,
  autoReady: true,
  player: null,
  videojs: null,
}))

vi.mock('video.js', () => {
  const fn = vi.fn((id, options, onReady) => {
    mocks.readyCallback = onReady
    if (mocks.autoReady && typeof onReady === 'function') {
      Promise.resolve().then(() => onReady())
    }
    return mocks.player
  })
  fn.getPlugin = vi.fn(() => true)
  mocks.videojs = fn
  return { default: fn }
})

vi.mock('./registerDownloadPlugin.js', () => ({ default: vi.fn() }))
vi.mock('./registerResizePlugin.js', () => ({ default: vi.fn() }))

vi.mock('@/common-components/utilities/UseSkillsAnnouncer.js', () => ({
  useSkillsAnnouncer: () => ({ polite: vi.fn() }),
}))

const createMockPlayer = () => {
  let disposed = false
  return {
    on: vi.fn(),
    addRemoteTextTrack: vi.fn((opts) => ({ track: { ...opts } })),
    removeRemoteTextTrack: vi.fn(),
    dispose: vi.fn(() => {
      disposed = true
    }),
    isDisposed: vi.fn(() => disposed),
  }
}

const baseOptions = (overrides = {}) => ({
  url: '/static/videos/sample.mp4',
  videoType: 'video/mp4',
  isAudio: false,
  captionsUrl: null,
  allowDownloads: false,
  ...overrides,
})

describe('VideoPlayer dynamic captions track syncing (#4156)', () => {
  let wrapper

  beforeEach(() => {
    vi.clearAllMocks()
    mocks.autoReady = true
    mocks.readyCallback = null
    mocks.player = createMockPlayer()
  })

  afterEach(() => {
    wrapper?.unmount()
    wrapper = null
  })

  it('attaches captions track once on player ready when captionsUrl is initially present', async () => {
    wrapper = mount(VideoPlayer, {
      props: {
        videoPlayerId: 'player-1',
        options: baseOptions({ captionsUrl: 'blob:initial-captions' }),
      },
    })
    await flushPromises()

    expect(wrapper.find('track').exists()).toBe(false)
    expect(mocks.player.addRemoteTextTrack).toHaveBeenCalledTimes(1)
    expect(mocks.player.addRemoteTextTrack).toHaveBeenCalledWith(
      {
        kind: 'captions',
        srclang: 'en',
        language: 'en',
        label: 'English',
        src: 'blob:initial-captions',
      },
      true,
    )
  })

  it('attaches captions track when captionsUrl arrives after mount, and replaces or removes it on subsequent updates', async () => {
    wrapper = mount(VideoPlayer, {
      props: {
        videoPlayerId: 'player-2',
        options: baseOptions({ captionsUrl: null }),
      },
    })
    await flushPromises()

    expect(mocks.player.addRemoteTextTrack).not.toHaveBeenCalled()

    await wrapper.setProps({ options: baseOptions({ captionsUrl: 'blob:late-captions' }) })
    await nextTick()

    expect(mocks.player.addRemoteTextTrack).toHaveBeenCalledTimes(1)
    expect(mocks.player.addRemoteTextTrack).toHaveBeenCalledWith(
      {
        kind: 'captions',
        srclang: 'en',
        language: 'en',
        label: 'English',
        src: 'blob:late-captions',
      },
      true,
    )
    const firstTrack = mocks.player.addRemoteTextTrack.mock.results[0].value

    await wrapper.setProps({ options: baseOptions({ captionsUrl: 'blob:updated-captions' }) })
    await nextTick()

    expect(mocks.player.removeRemoteTextTrack).toHaveBeenCalledTimes(1)
    expect(mocks.player.removeRemoteTextTrack).toHaveBeenCalledWith(firstTrack)
    expect(mocks.player.addRemoteTextTrack).toHaveBeenCalledTimes(2)
    expect(mocks.player.addRemoteTextTrack).toHaveBeenLastCalledWith(
      {
        kind: 'captions',
        srclang: 'en',
        language: 'en',
        label: 'English',
        src: 'blob:updated-captions',
      },
      true,
    )
    const secondTrack = mocks.player.addRemoteTextTrack.mock.results[1].value

    await wrapper.setProps({ options: baseOptions({ captionsUrl: null }) })
    await nextTick()

    expect(mocks.player.removeRemoteTextTrack).toHaveBeenCalledTimes(2)
    expect(mocks.player.removeRemoteTextTrack).toHaveBeenLastCalledWith(secondTrack)
  })

  it('attaches captions that arrive before the Video.js ready callback fires without duplicating tracks', async () => {
    mocks.autoReady = false
    wrapper = mount(VideoPlayer, {
      props: {
        videoPlayerId: 'player-3',
        options: baseOptions({ captionsUrl: null }),
      },
    })

    await wrapper.setProps({ options: baseOptions({ captionsUrl: 'blob:arrived-before-ready' }) })
    await nextTick()
    expect(mocks.player.addRemoteTextTrack).not.toHaveBeenCalled()

    mocks.readyCallback()
    expect(mocks.player.addRemoteTextTrack).toHaveBeenCalledTimes(1)
    expect(mocks.player.addRemoteTextTrack).toHaveBeenCalledWith(
      expect.objectContaining({ src: 'blob:arrived-before-ready' }),
      true,
    )
  })
})
