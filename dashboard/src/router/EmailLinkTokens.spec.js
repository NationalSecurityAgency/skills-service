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
import { afterEach, expect, it } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import {
  captureInitialPasswordResetToken,
  capturePasswordResetToken,
  clearPasswordResetToken,
  isEmailLinkPage,
  passwordResetToken,
} from './EmailLinkTokens.js'

afterEach(() => {
  clearPasswordResetToken()
  window.history.replaceState(null, '', '/')
})

it('captures the email fragment before the router saves a location', () => {
  window.history.replaceState({ current: '/reset-password#reset-fixture' }, '', '/reset-password#reset-fixture')

  captureInitialPasswordResetToken('/')

  expect(window.location.pathname).toBe('/reset-password')
  expect(window.location.hash).toBe('')
  expect(window.history.state).toBeNull()
  expect(passwordResetToken.value).toBe('reset-fixture')
})

it('cleans up legacy reset links without making the old token available', () => {
  window.history.replaceState(null, '', '/skilltree/reset-password/retired-fixture')

  captureInitialPasswordResetToken('/skilltree/')

  expect(window.location.pathname).toBe('/skilltree/reset-password')
  expect(passwordResetToken.value).toBe('')
})

it('captures a replacement fragment during in-app navigation', async () => {
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { name: 'ResetPassword', path: '/reset-password/:resetToken?', component: {} },
  ] })
  router.beforeEach(capturePasswordResetToken)
  await router.push('/reset-password')
  await router.push('/reset-password#replacement-fixture')

  expect(router.currentRoute.value.fullPath).toBe('/reset-password')
  expect(passwordResetToken.value).toBe('replacement-fixture')
})

it('identifies authentication URLs without excluding unrelated pages from telemetry', () => {
  expect(isEmailLinkPage('/reset-password/retired-fixture')).toBe(true)
  expect(isEmailLinkPage('/verify-email')).toBe(true)
  expect(isEmailLinkPage('/reset-password-confirmation')).toBe(false)
  expect(isEmailLinkPage('/administrator/projects/reset-password')).toBe(false)
})
