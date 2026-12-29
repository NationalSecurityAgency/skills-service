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
import { flushPromises, mount } from '@vue/test-utils';
import { ErrorMessage, Field } from 'vee-validate';
import { createPinia, setActivePinia } from 'pinia';
import { expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import AccessService from './AccessService.js';
import EmailVerifiedConfirmation from './EmailVerifiedConfirmation.vue';
import { captureSignupToken, useEmailVerificationInfo } from './UseEmailVerificationInfo.js';

vi.mock('./AccessService.js', () => ({ default: { completeSignup: vi.fn().mockResolvedValue({ success: true }) } }));
vi.mock('@/common-components/stores/UseAppConfig.js', () => ({
  useAppConfig: () => ({ maxFirstNameLength: 40, maxLastNameLength: 10, minPasswordLength: 8, maxPasswordLength: 40 }),
}));

const createSignupRouter = () => {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ name: 'EmailVerifiedConfirmation', path: '/verify-email/:token?/:email?', component: EmailVerifiedConfirmation }],
  });
  router.beforeEach(captureSignupToken);
  return router;
};

it('asks the mailbox owner to choose a password before completing signup', async () => {
  const pinia = createPinia();
  setActivePinia(pinia);
  const router = createSignupRouter();
  await router.push('/verify-email#signup-token');
  expect(router.currentRoute.value.fullPath).toBe('/verify-email');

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
  expect(wrapper.get('h1').text()).toBe('Finish creating your account');
  expect(AccessService.completeSignup).not.toHaveBeenCalled();

  await wrapper.get('input[name="firstName"]').setValue('Verified');
  await wrapper.get('input[name="lastName"]').setValue('Longlastname');
  await wrapper.get('input[name="password"]').setValue('new-password');
  await wrapper.get('input[name="passwordConfirmation"]').setValue('new-password');
  await vi.waitFor(() => expect(wrapper.text()).toContain('Last Name must be at most 10 characters'));

  await wrapper.get('input[name="lastName"]').setValue('Learner');
  await wrapper.get('form').trigger('submit');
  await vi.waitFor(() => expect(AccessService.completeSignup).toHaveBeenCalledExactlyOnceWith({
    token: 'signup-token', firstName: 'Verified', lastName: 'Learner', password: 'new-password',
  }));
  expect(wrapper.get('[data-cy="emailConfirmation"]').text()).toContain('Sign in with the password you just chose.');
});

it('removes old path-based tokens without making them available to the form', async () => {
  setActivePinia(createPinia());
  const router = createSignupRouter();

  await router.push('/verify-email/retired-token');

  expect(router.currentRoute.value.fullPath).toBe('/verify-email');
  expect(useEmailVerificationInfo().takeSignupToken()).toBe('');
});
