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
import { shallowMount } from '@vue/test-utils'
import { nextTick, reactive } from 'vue'
import { createPinia } from 'pinia'
import { useQuizConfig } from '@/stores/UseQuizConfig.js'
import { useQuizSummaryState } from '@/stores/UseQuizSummaryState.js'
import QuizPage from './QuizPage.vue'
import QuizService from './QuizService.js'
import EditQuiz from './testCreation/EditQuiz.vue'

const route = reactive({ params: { quizId: 'quiz1' } })
vi.mock('vue-router', async (importOriginal) => ({
  ...await importOriginal(),
  useRoute: () => route,
  useRouter: () => ({})
}))
vi.mock('./QuizService.js', () => ({
  default: { getQuizDefSummary: vi.fn() }
}))
vi.mock('@/common-components/utilities/UseSkillsAnnouncer.js', () => ({
  useSkillsAnnouncer: () => ({ polite: vi.fn() })
}))

describe('editing a quiz from its page', () => {
  const editButton = '[data-cy="editQuizButton"]'
  const firstQuiz = { quizId: 'quiz1', name: 'First Quiz', type: 'Quiz', numQuestions: 2 }
  const nextQuiz = { quizId: 'quiz2', name: 'Second Quiz', type: 'Survey', numQuestions: 3 }
  let pinia
  let summaries
  let wrapper

  beforeEach(() => {
    route.params.quizId = firstQuiz.quizId
    pinia = createPinia()
    summaries = useQuizSummaryState(pinia)
    useQuizConfig(pinia).loadingQuizConfig = false
    QuizService.getQuizDefSummary.mockReset()
  })

  afterEach(() => {
    wrapper?.unmount()
  })

  function mountQuizPage() {
    return shallowMount(QuizPage, {
      global: {
        plugins: [pinia],
        stubs: {
          PageHeader: { props: ['loading'], template: '<div v-if="!loading"><slot name="subSubTitle" /></div>' },
          RouterLink: true,
          SkillsButton: { template: '<button />' }
        }
      }
    })
  }

  it('opens the dialog with the quiz from the initial summary request', async () => {
    let resolveSummary
    // The race occurred when the router's request finished while a second request was pending.
    QuizService.getQuizDefSummary
      .mockReturnValueOnce(new Promise((resolve) => { resolveSummary = resolve }))
      .mockReturnValue(new Promise(() => {}))
    const initialLoad = summaries.loadQuizSummary(firstQuiz.quizId)
    wrapper = mountQuizPage()

    expect(wrapper.find(editButton).exists()).toBe(false)
    resolveSummary(firstQuiz)
    await initialLoad
    await nextTick()

    await wrapper.get(editButton).trigger('click')
    expect(wrapper.getComponent(EditQuiz).props('quiz')).toMatchObject(firstQuiz)
    expect(QuizService.getQuizDefSummary).toHaveBeenCalledExactlyOnceWith(firstQuiz.quizId)
  })

  it('closes the dialog on navigation and keeps a late refresh from replacing the active quiz', async () => {
    let resolveOldSummary
    QuizService.getQuizDefSummary
      .mockResolvedValueOnce(firstQuiz)
      .mockReturnValueOnce(new Promise((resolve) => { resolveOldSummary = resolve }))
      .mockResolvedValueOnce(nextQuiz)
    await summaries.loadQuizSummary(firstQuiz.quizId)
    wrapper = mountQuizPage()
    await wrapper.get(editButton).trigger('click')

    const oldRefresh = summaries.loadQuizSummary(firstQuiz.quizId)
    const nextLoad = summaries.loadQuizSummary(nextQuiz.quizId)
    route.params.quizId = nextQuiz.quizId
    await nextLoad
    expect(wrapper.findComponent(EditQuiz).exists()).toBe(false)

    resolveOldSummary(firstQuiz)
    await oldRefresh
    await nextTick()

    await wrapper.get(editButton).trigger('click')
    expect(wrapper.getComponent(EditQuiz).props('quiz')).toMatchObject(nextQuiz)
  })
})
