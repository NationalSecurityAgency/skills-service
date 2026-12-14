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
import { flushPromises, mount, shallowMount } from '@vue/test-utils'
import { reactive, shallowRef } from 'vue'
import { createPinia } from 'pinia'
import { useProjectUserState } from '@/stores/UseProjectUserState.js'
import SkillsDisplayPreview from './SkillsDisplayPreview.vue'
import UserPage from './UserPage.vue'

const mocks = vi.hoisted(() => ({
  remove: vi.fn(), push: vi.fn(), msgOk: vi.fn(), focus: vi.fn(),
  getUserInfo: vi.fn(), getUserTags: vi.fn(), isUserArchived: vi.fn(), getUserSkillsMetrics: vi.fn(),
  config: { isReadOnlyProj: false, afterProjConfigStateLoaded: vi.fn() },
  attributes: { loadingConfig: false, loadConfigStateIfNeeded: vi.fn() },
  theme: { theme: {} }
}))
vi.mock('./UsersService.js', () => ({
  default: {
    removeUserFromProject: mocks.remove,
    getUserInfo: mocks.getUserInfo,
    getUserTags: mocks.getUserTags,
    isUserArchived: mocks.isUserArchived,
    getUserSkillsMetrics: mocks.getUserSkillsMetrics
  }
}))
const route = reactive({ params: {} })
vi.mock('vue-router', () => ({
  useRoute: () => route,
  useRouter: () => ({ push: mocks.push })
}))
vi.mock('@/common-components/stores/UseAppConfig.js', () => ({ useAppConfig: () => ({ userPageTagsToDisplay: 'team/Team' }) }))
vi.mock('@/stores/UseProjConfig.js', () => ({ useProjConfig: () => mocks.config }))
vi.mock('@/common-components/stores/UseAppConfig.js', () => ({ useAppConfig: () => ({ aiLabel: 'AI' }) }))
vi.mock('@/skills-display/stores/UseSkillsDisplayAttributesState.js', () => ({ useSkillsDisplayAttributesState: () => mocks.attributes }))
vi.mock('@/skills-display/stores/UseSkillsDisplayThemeState.js', () => ({ useSkillsDisplayThemeState: () => mocks.theme }))
vi.mock('@/components/utils/modal/UseDialogMessages.js', () => ({ useDialogMessages: () => ({ msgOk: mocks.msgOk }) }))
vi.mock('@/stores/UseFocusState.js', () => ({ useFocusState: () => ({ setElementId: mocks.focus }) }))

const previewStubs = {
  SubPageHeader: { template: '<div><slot /></div>' },
  SkillsButton: { props: ['disabled', 'loading'], template: '<button :disabled="disabled" @click="$emit(\'click\')">Remove User</button>' },
  Message: { template: '<div><slot /></div>' },
  SkillsSpinner: true,
  SkillsDisplayHome: true,
  RemovalValidation: true
}

describe('project user removal', () => {
  let wrapper
  let userIdentity
  beforeEach(async () => {
    vi.clearAllMocks()
    route.params = { projectId: 'proj1', userId: 'learner' }
    userIdentity = shallowRef({ ...route.params, routeUserId: route.params.userId, userIdForDisplay: 'LearnerDisplayId' })
    mocks.config.afterProjConfigStateLoaded.mockResolvedValue({})
    mocks.push.mockResolvedValue(undefined)
    wrapper = shallowMount(SkillsDisplayPreview, {
      global: {
        provide: { userIdentity },
        stubs: previewStubs
      }
    })
    await flushPromises()
  })
  afterEach(() => wrapper.unmount())

  const submit = async () => {
    await wrapper.get('[data-cy="removeProjectUserBtn"]').trigger('click')
    wrapper.getComponent({ name: 'RemovalValidation' }).vm.$emit('do-remove')
    await flushPromises()
  }

  it('prevents duplicate requests while pending and navigates after success', async () => {
    let resolve
    mocks.remove.mockReturnValue(new Promise((done) => { resolve = done }))
    await submit()
    expect(wrapper.getComponent({ name: 'RemovalValidation' }).props('itemName')).toBe('LearnerDisplayId')
    expect(wrapper.get('[data-cy="removeProjectUserBtn"]').element.disabled).toBe(true)
    wrapper.getComponent({ name: 'RemovalValidation' }).vm.$emit('do-remove')
    await flushPromises()
    expect(mocks.remove).toHaveBeenCalledExactlyOnceWith('proj1', 'learner')
    expect(mocks.push).not.toHaveBeenCalled()
    resolve({ success: true })
    await flushPromises()
    expect(mocks.push).toHaveBeenCalledWith({ name: 'ProjectUsers', params: { projectId: 'proj1' } })
    expect(mocks.msgOk).toHaveBeenCalledWith({ header: 'User Removed', message: 'User LearnerDisplayId was removed from this project.' })
    expect(mocks.focus).toHaveBeenCalledWith('mainContent1')
    expect(wrapper.get('[data-cy="removeProjectUserBtn"]').element.disabled).toBe(false)
  })

  it('invalidates an open confirmation immediately when the route changes', async () => {
    const removeButton = wrapper.get('[data-cy="removeProjectUserBtn"]')
    await removeButton.trigger('click')
    const dialog = wrapper.getComponent({ name: 'RemovalValidation' })

    route.params = { projectId: 'proj1', userId: 'other' }
    dialog.vm.$emit('do-remove')
    await flushPromises()

    expect(mocks.remove).not.toHaveBeenCalled()
    expect(wrapper.findComponent({ name: 'RemovalValidation' }).exists()).toBe(false)
    expect(removeButton.element.disabled).toBe(true)
  })

  it.each(['userId', 'userIdForDisplay'])('keeps removal disabled when the current user has no %s', async (field) => {
    userIdentity.value = { ...userIdentity.value, [field]: '' }
    await flushPromises()

    expect(wrapper.get('[data-cy="removeProjectUserBtn"]').element.disabled).toBe(true)
    expect(wrapper.findComponent({ name: 'RemovalValidation' }).exists()).toBe(false)
  })

  it.each([
    ['unsuccessful result', { success: false, explanation: 'Finalization is running' }, false, 'Finalization is running'],
    ['HTTP error', { response: { data: { explanation: 'Access denied' } } }, true, 'Access denied'],
    ['unexpected error', new Error('offline'), true, 'The user could not be removed. Please try again.'],
    ['result without explanation', { success: false }, false, 'The user could not be removed. Please try again.']
  ])('shows %s without navigating and permits retry', async (_name, result, reject, message) => {
    if (reject) mocks.remove.mockRejectedValueOnce(result)
    else mocks.remove.mockResolvedValueOnce(result)
    await submit()
    expect(wrapper.get('[data-cy="removeProjectUserError"]').text()).toBe(message)
    expect(mocks.push).not.toHaveBeenCalled()
    expect(mocks.msgOk).not.toHaveBeenCalled()
    expect(wrapper.get('[data-cy="removeProjectUserBtn"]').element.disabled).toBe(false)
    mocks.remove.mockResolvedValueOnce({ success: true })
    await submit()
    expect(wrapper.find('[data-cy="removeProjectUserError"]').exists()).toBe(false)
    expect(mocks.remove).toHaveBeenCalledTimes(2)
    expect(mocks.push).toHaveBeenCalledTimes(1)
  })
})

describe('user details on a reused user page', () => {
  let wrapper

  afterEach(() => {
    wrapper?.unmount()
    wrapper = undefined
  })

  it.each([
    { projectId: 'proj1', userId: 'other' },
    { projectId: 'proj2', userId: 'learner' }
  ])('ignores a late refresh for the previous route when navigating to $projectId/$userId', async (nextTarget) => {
    vi.clearAllMocks()
    const previousTarget = { projectId: 'proj1', userId: 'learner' }
    route.params = previousTarget
    const pinia = createPinia()
    let resolveCurrentMetrics
    mocks.getUserInfo.mockImplementation(async (_projectId, userId) => ({ userId, userIdForDisplay: userId }))
    mocks.getUserTags.mockResolvedValue([])
    mocks.isUserArchived.mockResolvedValue(false)
    mocks.getUserSkillsMetrics
      .mockResolvedValueOnce({ numSkills: 42, userTotalPoints: 100 })
      .mockReturnValueOnce(new Promise((resolve) => { resolveCurrentMetrics = resolve }))
      .mockResolvedValue({ numSkills: 41, userTotalPoints: 90 })

    wrapper = shallowMount(UserPage, { global: { plugins: [pinia] } })
    await flushPromises()
    const header = wrapper.getComponent({ name: 'ProjectPageHeader' })
    const getCounts = () => header.props('options').stats.map(({ count }) => count)
    expect(getCounts()).toEqual([42, 100])

    route.params = nextTarget
    await flushPromises()
    expect(getCounts()).toEqual([])

    // A deletion on the previous page finishes after the new metrics request starts.
    const projectUserState = useProjectUserState(pinia)
    await projectUserState.loadUserDetailsState(previousTarget.projectId, previousTarget.userId)
    expect(getCounts()).toEqual([])
    expect(mocks.getUserSkillsMetrics).toHaveBeenCalledTimes(2)

    resolveCurrentMetrics({ numSkills: 3, userTotalPoints: 10 })
    await flushPromises()
    expect(header.props('options').subTitle).toBe(`ID: ${nextTarget.userId}`)
    expect(getCounts()).toEqual([3, 10])

    mocks.getUserSkillsMetrics.mockResolvedValueOnce({ numSkills: 2, userTotalPoints: 5 })
    await projectUserState.loadUserDetailsState(nextTarget.projectId, nextTarget.userId)
    await flushPromises()
    expect(getCounts()).toEqual([2, 5])
  })

  it.each([
    ['user', { projectId: 'proj1', userId: 'OtherID' }, 'canonical-otherid'],
    ['project', { projectId: 'proj2', userId: 'LearnerID' }, 'learnerid']
  ])('uses the latest canonical identity for removal when only the %s changes', async (_param, nextTarget, canonicalUserId) => {
    vi.clearAllMocks()
    route.params = { projectId: 'proj1', userId: 'LearnerID' }
    let resolveOldInfo
    let resolveOldMetrics
    let resolveCurrentInfo
    mocks.getUserInfo
      .mockReturnValueOnce(new Promise((resolve) => { resolveOldInfo = resolve }))
      .mockReturnValueOnce(new Promise((resolve) => { resolveCurrentInfo = resolve }))
    mocks.getUserSkillsMetrics
      .mockReturnValueOnce(new Promise((resolve) => { resolveOldMetrics = resolve }))
      .mockResolvedValueOnce({ numSkills: 3, userTotalPoints: 10 })
    mocks.getUserTags.mockResolvedValue([])
    mocks.isUserArchived.mockResolvedValue(false)
    mocks.config.afterProjConfigStateLoaded.mockResolvedValue({})
    mocks.remove.mockResolvedValueOnce({ success: true })
    mocks.push.mockResolvedValue(undefined)

    wrapper = mount(UserPage, {
      global: {
        plugins: [createPinia()],
        stubs: {
          ...previewStubs,
          ProjectPageHeader: true,
          Navigation: { components: { SkillsDisplayPreview }, template: '<SkillsDisplayPreview />' }
        }
      }
    })

    route.params = nextTarget
    await flushPromises()

    expect(mocks.getUserInfo).toHaveBeenNthCalledWith(1, 'proj1', 'LearnerID')
    expect(mocks.getUserInfo).toHaveBeenNthCalledWith(2, nextTarget.projectId, nextTarget.userId)
    expect(wrapper.find('[data-cy="removeProjectUserBtn"]').exists()).toBe(false)

    resolveCurrentInfo({ userId: canonicalUserId, userIdForDisplay: 'CurrentDisplayId' })
    await flushPromises()
    resolveOldInfo({ userId: 'learnerid', userIdForDisplay: 'OldDisplayId' })
    resolveOldMetrics({ numSkills: 42, userTotalPoints: 100 })
    await flushPromises()

    const header = wrapper.getComponent({ name: 'ProjectPageHeader' })
    expect(header.props('options').subTitle).toBe('ID: CurrentDisplayId')
    expect(header.props('options').stats.map(({ count }) => count)).toEqual([3, 10])
    const removeButton = wrapper.get('[data-cy="removeProjectUserBtn"]')
    expect(removeButton.element.disabled).toBe(false)
    await removeButton.trigger('click')
    const dialog = wrapper.getComponent({ name: 'RemovalValidation' })
    expect(dialog.props('itemName')).toBe('CurrentDisplayId')
    dialog.vm.$emit('do-remove')
    await flushPromises()

    expect(mocks.remove).toHaveBeenCalledExactlyOnceWith(nextTarget.projectId, canonicalUserId)
    expect(mocks.msgOk).toHaveBeenCalledWith({ header: 'User Removed', message: 'User CurrentDisplayId was removed from this project.' })
  })
})
