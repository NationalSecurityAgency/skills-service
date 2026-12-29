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
import { ref } from 'vue'
import { useExportUtil } from '@/components/utils/UseExportUtil.js'
import SkillsClientPath from '@/router/SkillsClientPath.js'
import { useSkillsDisplayParentFrameState } from '@/skills-display/stores/UseSkillsDisplayParentFrameState.js'

export const useQuizAttachmentDownload = () => {
  const frameState = SkillsClientPath.isSkillsClientIframePath() ? useSkillsDisplayParentFrameState() : null
  const { ajaxDownload } = useExportUtil()
  const attachmentDownloadError = ref('')

  const downloadQuizAttachment = async (event) => {
    if (!frameState?.authToken || (event.type === 'auxclick' && event.button !== 1)) return

    const link = event.target?.closest?.('a[href]')
    if (!link || link.origin !== window.location.origin || link.username || link.password ||
        !/^\/api\/download\/[^/]+$/.test(link.pathname)) return

    // A browser navigation cannot send the iframe's bearer token. Axios can.
    event.preventDefault()
    event.stopPropagation()
    attachmentDownloadError.value = ''
    try {
      await ajaxDownload(link.pathname, { alwaysReturnContentDispositionForPdf: true }, { handleError: false })
    } catch (error) {
      if (error.code !== 'ERR_CANCELED') {
        attachmentDownloadError.value = 'Unable to download the attachment. Please try again.'
      }
    }
  }

  return { attachmentDownloadError, downloadQuizAttachment }
}
