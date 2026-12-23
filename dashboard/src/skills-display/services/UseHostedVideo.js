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
import { computed, ref, toValue, watch } from 'vue'
import { useObjectUrl } from '@vueuse/core'
import axios from 'axios'
import SkillsClientPath from '@/router/SkillsClientPath.js'
import { useSkillsDisplayParentFrameState } from '@/skills-display/stores/UseSkillsDisplayParentFrameState.js'

export const useHostedVideo = (videoUrl) => {
  const parentFrameState = SkillsClientPath.isSkillsClientIframePath() ? useSkillsDisplayParentFrameState() : null
  const usesBearerAuth = computed(() => !!parentFrameState?.authToken)
  const authenticatedVideoUrl = computed(() => {
    const source = toValue(videoUrl)
    if (!source || !usesBearerAuth.value) return null

    try {
      const url = new URL(source, window.location.href)
      if (url.origin === window.location.origin && !url.username && !url.password &&
          /^\/api\/download\/[^/]+$/.test(url.pathname)) return url.href
    } catch {
      // Leave invalid URLs to the player, just as for external media.
    }
    return null
  })

  const videoBlob = ref(null)
  const videoObjectUrl = useObjectUrl(videoBlob)
  const videoFilename = ref('')
  const videoUnavailable = ref(false)

  watch(authenticatedVideoUrl, async (url, _, onCleanup) => {
    videoBlob.value = null
    videoFilename.value = ''
    videoUnavailable.value = false
    if (!url) return

    const controller = new AbortController()
    onCleanup(() => controller.abort())
    try {
      // The native media element cannot send the iframe's bearer header.
      const { data, headers } = await axios.get(url, {
        responseType: 'blob', signal: controller.signal, handleError: false,
      })
      if (!controller.signal.aborted) {
        videoFilename.value = headers['content-disposition']?.match(/filename="([^"]+)"/i)?.[1] || ''
        videoBlob.value = data
      }
    } catch {
      if (!controller.signal.aborted) videoUnavailable.value = true
    }
  }, { immediate: true })

  return {
    usesBearerAuth,
    playableVideoUrl: computed(() => authenticatedVideoUrl.value ? videoObjectUrl.value : toValue(videoUrl)),
    videoLoading: computed(() => !!authenticatedVideoUrl.value && !videoObjectUrl.value && !videoUnavailable.value),
    videoFilename,
    videoUnavailable,
  }
}
