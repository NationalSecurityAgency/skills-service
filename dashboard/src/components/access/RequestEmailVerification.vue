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
import { computed, ref } from 'vue';
import { useRouter } from 'vue-router';
import AccessService from "@/components/access/AccessService.js";
import AccessPageCard from '@/components/access/AccessPageCard.vue';
import {useEmailVerificationInfo} from "@/components/access/UseEmailVerificationInfo.js";

const emailVerificationInfo = useEmailVerificationInfo()

const router = useRouter();
const sending = ref(false);
const error = ref('');

const explanationReason = computed(() => {
  if( emailVerificationInfo.reason === 'UserTokenExpired' ) {
    return 'Your signup link has expired. Request a new link to finish creating your account.';
  } else if ( emailVerificationInfo.reason === 'GeneralError' ) {
    return 'This signup link is no longer valid. Request a new link to finish creating your account.';
  }
  return '';
})

const resend = async () => {
  sending.value = true;
  error.value = '';
  try {
    await AccessService.requestSignupLink(emailVerificationInfo.email);
    await router.push({ name: 'EmailVerificationSent' });
  } catch (err) {
    error.value = err.response?.data?.explanation ?? 'Unable to request a new signup link. Please try again.';
  } finally {
    sending.value = false;
  }
};
</script>

<template>
  <AccessPageCard icon="fas fa-envelope-open-text" labelled-by="verification-required-title">
    <div data-cy="confirmEmailTitle">
      <p class="mb-2 text-xs font-bold uppercase tracking-[0.12em] text-blue-600">Account verification</p>
      <h1 id="verification-required-title" class="m-0 text-[clamp(1.5rem,4vw,2rem)] leading-[1.2] text-gray-900">
        Email verification required
      </h1>
    </div>

    <div class="mt-4 text-gray-600" data-cy="confirmEmailExplanation">
      <p v-if="explanationReason" class="mx-auto max-w-108 leading-[1.7]">
        {{ explanationReason }}
      </p>
      <div v-else class="mx-auto max-w-108 leading-[1.7]">
        <p>You must first validate your email address in order to start using SkillTree.</p>
        <p>
          An email verification code has been sent to
          <span class="font-semibold text-gray-800">{{ emailVerificationInfo.email }}</span>.
        </p>
        <p>Please check your email and confirm your email address to complete your SkillTree account creation, or resend a new verification code.</p>
      </div>
    </div>

    <div class="mt-7 text-center">
      <Message v-if="error" severity="error" :closable="false">{{ error }}</Message>
      <SkillsButton v-if="emailVerificationInfo.email"
        variant="outline-primary"
        data-cy="resendConfirmationCodeButton"
        aria-label="Resend Email Confirmation Code"
        icon="fas fa-arrow-circle-right"
        label="Resend Email Confirmation Code"
        :loading="sending"
        :disabled="sending"
        @click="resend" />
      <router-link v-else class="font-semibold text-blue-700 underline" :to="{ name: 'RequestAccount' }">
        Request a new signup link
      </router-link>
    </div>
  </AccessPageCard>
</template>
