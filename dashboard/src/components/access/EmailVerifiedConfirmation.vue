/*
Copyright 2024 SkillTree

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/
<script setup>
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue';
import { useRouter } from 'vue-router';
import { useForm } from 'vee-validate';
import { object, ref as fieldRef, string } from 'yup';
import { useAppConfig } from '@/common-components/stores/UseAppConfig.js';
import AccessService from '@/components/access/AccessService.js';
import AccessPageCard from '@/components/access/AccessPageCard.vue';
import { useEmailVerificationInfo } from '@/components/access/UseEmailVerificationInfo.js';

const router = useRouter();
const appConfig = useAppConfig();
const emailVerificationInfo = useEmailVerificationInfo();
const signupLink = computed(() => emailVerificationInfo.signupLink);

const error = ref('');
const completed = ref(false);
const submittingLink = shallowRef(null);
const isSubmitting = computed(() => signupLink.value !== null && submittingLink.value === signupLink.value);
const { meta, handleSubmit, resetForm } = useForm({
  validationSchema: object({
    firstName: string().trim().required().max(appConfig.maxFirstNameLength).label('First Name'),
    lastName: string().trim().required().max(appConfig.maxLastNameLength).label('Last Name'),
    password: string().required().min(appConfig.minPasswordLength).max(appConfig.maxPasswordLength).label('New Password'),
    passwordConfirmation: string().required().oneOf([fieldRef('password')], 'Passwords must match').label('Confirm Password'),
  }),
});

watch(signupLink, () => {
  error.value = '';
  completed.value = false;
  resetForm();
});
onBeforeUnmount(emailVerificationInfo.clearSignupToken);

const completeSignup = (event) => {
  // Bind the submit to the link that was active before form validation started.
  const link = signupLink.value;
  return handleSubmit(async ({ firstName, lastName, password }) => {
    if (!link || signupLink.value !== link || submittingLink.value === link) return;
    submittingLink.value = link;
    error.value = '';
    try {
      await AccessService.completeSignup({ token: link.token, firstName, lastName, password });
      if (signupLink.value === link) completed.value = true;
    } catch (err) {
      if (signupLink.value !== link) return;
      const { errorCode, explanation } = err.response?.data ?? {};
      if (errorCode === 'InvalidEmailVerificationToken' || errorCode === 'UserTokenExpired') {
        emailVerificationInfo.setEmail('');
        emailVerificationInfo.setReason(errorCode === 'UserTokenExpired' ? errorCode : 'GeneralError');
        await router.replace({ name: 'RequestEmailVerification' });
        return;
      }
      error.value = explanation ?? 'Unable to finish creating your account. Please try again.';
    } finally {
      if (submittingLink.value === link) submittingLink.value = null;
    }
  })(event);
};
</script>

<template>
  <AccessPageCard icon="fas fa-envelope-circle-check" labelled-by="verification-title">
    <h1 id="verification-title" class="m-0 text-[clamp(1.75rem,5vw,2.25rem)] leading-[1.2] text-gray-900">
      {{ completed ? 'Your account is ready' : 'Finish creating your account' }}
    </h1>
    <div v-if="completed" data-cy="emailConfirmation">
      <p class="my-4 leading-[1.7] text-gray-600">Your email is confirmed. Sign in with the password you just chose.</p>
      <router-link class="inline-block no-underline" :to="{ name: 'Login' }">
        <SkillsButton data-cy="loginPage" icon="fas fa-sign-in-alt" label="Sign in" outlined />
      </router-link>
    </div>
    <div v-else-if="!signupLink">
      <p class="my-4 text-gray-600">This signup link is no longer available. Request a new link to finish creating your account.</p>
      <router-link class="font-semibold text-blue-700 underline" :to="{ name: 'RequestAccount' }">Request a new signup link</router-link>
    </div>
    <form v-else class="mt-4 flex flex-col gap-2 text-left" @submit="completeSignup">
      <p class="mb-2 leading-[1.7] text-gray-600">Enter your name and choose a password to confirm your email and complete signup.</p>
      <SkillsTextInput id="firstName" name="firstName" label="First Name" autocomplete="given-name" size="small"
                       data-cy="completeSignupFirstName" :is-required="true" :disabled="isSubmitting" />
      <SkillsTextInput id="lastName" name="lastName" label="Last Name" autocomplete="family-name" size="small"
                       data-cy="completeSignupLastName" :is-required="true" :disabled="isSubmitting" />
      <SkillsTextInput id="password" name="password" label="New Password" type="password" autocomplete="new-password" size="small"
                       data-cy="completeSignupPassword" :is-required="true" :disabled="isSubmitting" />
      <SkillsTextInput id="passwordConfirmation" name="passwordConfirmation" label="Confirm Password" type="password"
                       autocomplete="new-password" size="small" data-cy="completeSignupPasswordConfirmation"
                       :is-required="true" :disabled="isSubmitting" />
      <Message v-if="error" severity="error" :closable="false" data-cy="completeSignupError">{{ error }}</Message>
      <div class="mt-4 text-center">
        <SkillsButton type="submit" label="Create Account" icon="fas fa-arrow-circle-right" variant="outline-success"
                      data-cy="completeSignupButton" :loading="isSubmitting" :disabled="!meta.valid || isSubmitting" />
      </div>
    </form>
  </AccessPageCard>
</template>
