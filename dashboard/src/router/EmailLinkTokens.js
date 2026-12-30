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
import { readonly, shallowRef } from 'vue'

const capturedResetToken = shallowRef('')
export const passwordResetToken = readonly(capturedResetToken)
export const clearPasswordResetToken = () => { capturedResetToken.value = '' }

export const isEmailLinkPage = (path) => /^\/(?:verify-email|reset-password)(?:\/|$)/i.test(path)

export const captureInitialPasswordResetToken = (baseUrl) => {
  const resetPath = `${baseUrl}reset-password`
  const { pathname, hash } = window.location
  const path = pathname.toLowerCase()
  const normalizedResetPath = resetPath.toLowerCase()
  if (path !== normalizedResetPath && !path.startsWith(`${normalizedResetPath}/`)) return

  // Keep the token out of the router's initial location and history state.
  capturedResetToken.value = /^\/?$/.test(path.slice(normalizedResetPath.length)) ? hash.slice(1) : ''
  window.history.replaceState(null, '', resetPath)
}

export const capturePasswordResetToken = (to) => {
  if (to.name === 'ResetPassword' && (to.hash || to.params.resetToken)) {
    capturedResetToken.value = to.params.resetToken ? '' : to.hash.slice(1)
    return { name: 'ResetPassword', params: { resetToken: '' }, replace: true }
  }
}
