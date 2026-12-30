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
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils';
import { ErrorMessage, Field } from 'vee-validate';
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import AccessService from './AccessService.js';
import EmailVerifiedConfirmation from './EmailVerifiedConfirmation.vue';
import { captureSignupToken, useEmailVerificationInfo } from './UseEmailVerificationInfo.js';

vi.mock('./AccessService.js', () => ({ default: { completeSignup: vi.fn().mockResolvedValue({ success: true }) } }));
vi.mock('@/common-components/stores/UseAppConfig.js', () => ({
  useAppConfig: () => ({ maxFirstNameLength: 40, maxLastNameLength: 10, minPasswordLength: 8, maxPasswordLength: 40 }),
}));

enableAutoUnmount(afterEach);
afterEach(() => vi.clearAllMocks());

const createSignupRouter = () => {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { name: 'EmailVerifiedConfirmation', path: '/verify-email/:token?/:email?', component: EmailVerifiedConfirmation },
      { name: 'RequestEmailVerification', path: '/request-email-verification', component: { template: '<div />' } },
    ],
  });
  router.beforeEach(captureSignupToken);
  return router;
};

const mountSignup = async () => {
  const pinia = createPinia();
  setActivePinia(pinia);
  const router = createSignupRouter();
  await router.push('/verify-email#signup-token');

  const wrapper = mount(EmailVerifiedConfirmation, {
    global: {
      plugins: [pinia, router],
      stubs: {
        AccessPageCard: { template: '<section><slot /></section>' },
        SkillsTextInput: {
          components: { ErrorMessage, Field },
          inheritAttrs: false,
          props: ['name', 'type'],
          template: '<Field :name="name" :type="type || \'text\'" /><ErrorMessage :name="name" />',
        },
        SkillsButton: { template: '<button><slot /></button>' },
        RouterLink: true,
        Message: true,
      },
    },
  });
  await flushPromises();
  return { router, wrapper };
};

const fillSignup = async (wrapper, lastName = 'Learner') => {
  await wrapper.get('input[name="firstName"]').setValue('Verified');
  await wrapper.get('input[name="lastName"]').setValue(lastName);
  await wrapper.get('input[name="password"]').setValue('new-password');
  await wrapper.get('input[name="passwordConfirmation"]').setValue('new-password');
};

it('asks the mailbox owner to choose a password before completing signup', async () => {
  const { router, wrapper } = await mountSignup();
  expect(router.currentRoute.value.fullPath).toBe('/verify-email');
  expect(wrapper.get('h1').text()).toBe('Finish creating your account');
  expect(AccessService.completeSignup).not.toHaveBeenCalled();

  await fillSignup(wrapper, 'Longlastname');
  await vi.waitFor(() => expect(wrapper.text()).toContain('Last Name must be at most 10 characters'));

  await wrapper.get('input[name="lastName"]').setValue('Learner');
  await wrapper.get('form').trigger('submit');
  await vi.waitFor(() => expect(AccessService.completeSignup).toHaveBeenCalledExactlyOnceWith({
    token: 'signup-token', firstName: 'Verified', lastName: 'Learner', password: 'new-password',
  }));
  expect(wrapper.get('[data-cy="emailConfirmation"]').text()).toContain('Sign in with the password you just chose.');
});

it.each(['success', 'expiration'])('ignores a stale %s while submitting a replacement link', async (outcome) => {
  const first = Promise.withResolvers();
  const replacement = Promise.withResolvers();
  AccessService.completeSignup.mockReturnValueOnce(first.promise).mockReturnValueOnce(replacement.promise);
  const { router, wrapper } = await mountSignup();
  await fillSignup(wrapper);
  await wrapper.get('form').trigger('submit');
  await vi.waitFor(() => expect(AccessService.completeSignup).toHaveBeenCalledTimes(1));

  await router.push('/verify-email#replacement-token');
  await flushPromises();
  expect(router.currentRoute.value.fullPath).toBe('/verify-email');
  expect(wrapper.findAll('input').map(({ element }) => element.value)).toEqual(['', '', '', '']);
  await fillSignup(wrapper);
  await wrapper.get('form').trigger('submit');
  await vi.waitFor(() => expect(AccessService.completeSignup).toHaveBeenLastCalledWith({
    token: 'replacement-token', firstName: 'Verified', lastName: 'Learner', password: 'new-password',
  }));

  if (outcome === 'success') first.resolve();
  else first.reject({ response: { data: { errorCode: 'UserTokenExpired' } } });
  await flushPromises();
  expect(router.currentRoute.value.name).toBe('EmailVerifiedConfirmation');
  expect(wrapper.find('[data-cy="emailConfirmation"]').exists()).toBe(false);
  expect(wrapper.find('[data-cy="completeSignupError"]').exists()).toBe(false);
  expect(wrapper.get('[data-cy="completeSignupButton"]').element.disabled).toBe(true);

  replacement.resolve();
  await flushPromises();
  expect(wrapper.find('[data-cy="emailConfirmation"]').exists()).toBe(true);

  await router.push('/verify-email#third-token');
  await flushPromises();
  expect(wrapper.find('[data-cy="emailConfirmation"]').exists()).toBe(false);
  expect(wrapper.findAll('input').map(({ element }) => element.value)).toEqual(['', '', '', '']);
});

it('removes old path-based tokens without making them available to the form', async () => {
  setActivePinia(createPinia());
  const router = createSignupRouter();

  await router.push('/verify-email/retired-token');

  expect(router.currentRoute.value.fullPath).toBe('/verify-email');
  expect(useEmailVerificationInfo().signupLink).toBeNull();
});
