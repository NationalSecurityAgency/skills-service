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
import { Field } from 'vee-validate';
import { expect, it, vi } from 'vitest';
import AccessService from './AccessService.js';
import EmailVerifiedConfirmation from './EmailVerifiedConfirmation.vue';

vi.mock('./AccessService.js', () => ({ default: { completeSignup: vi.fn().mockResolvedValue({ success: true }) } }));
vi.mock('vue-router', () => ({ useRouter: () => ({ replace: vi.fn() }) }));
vi.mock('@/common-components/stores/UseAppConfig.js', () => ({
  useAppConfig: () => ({ maxFirstNameLength: 40, minPasswordLength: 8, maxPasswordLength: 40 }),
}));
vi.mock('./UseEmailVerificationInfo.js', () => ({ useEmailVerificationInfo: () => ({}) }));

it('asks the mailbox owner to choose a password before completing signup', async () => {
  const wrapper = mount(EmailVerifiedConfirmation, {
    props: { token: 'signup-token' },
    global: {
      stubs: {
        AccessPageCard: { template: '<section><slot /></section>' },
        SkillsTextInput: {
          components: { Field },
          inheritAttrs: false,
          props: ['name', 'type'],
          template: '<Field :name="name" :type="type || \'text\'" />',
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
  await wrapper.get('input[name="lastName"]').setValue('Learner');
  await wrapper.get('input[name="password"]').setValue('new-password');
  await wrapper.get('input[name="passwordConfirmation"]').setValue('new-password');
  await wrapper.get('form').trigger('submit');
  await vi.waitFor(() => expect(AccessService.completeSignup).toHaveBeenCalledExactlyOnceWith({
    token: 'signup-token', firstName: 'Verified', lastName: 'Learner', password: 'new-password',
  }));
  expect(wrapper.get('[data-cy="emailConfirmation"]').text()).toContain('Sign in with the password you just chose.');
});
