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
import { computed } from 'vue'
import { useDebounceFn } from '@vueuse/core'
import MarkdownEditor from '@/common-components/utilities/markdown/MarkdownEditor.vue'
import { useAppConfig } from '@/common-components/stores/UseAppConfig.js'
import { useSkillsDisplayService } from '@/skills-display/services/UseSkillsDisplayService.js'
import { useSkillsDisplayAttributesState } from '@/skills-display/stores/UseSkillsDisplayAttributesState.js'
import { object, string } from 'yup'
import { useForm } from 'vee-validate'

const props = defineProps({
    isHonorSystem: Boolean,
    isApprovalRequired: Boolean,
    isJustitificationRequired: Boolean,
    skill: Object
  }
)
const emit = defineEmits(['cancel', 'report-skill'])

const attributes = useSkillsDisplayAttributesState()
const appConfig = useAppConfig()
const skillsDisplayService = useSkillsDisplayService()
const allowAttachments = computed(() => {
  const approvalProjectId = props.skill.selfReporting?.approvalProjectId
  return !!approvalProjectId && approvalProjectId.toLowerCase() === attributes.projectId?.toLowerCase()
})

const validateJustification = useDebounceFn((value, context) => {
  return skillsDisplayService.validateApprovalJustification(props.skill, value).then((result) => {
    return result.valid || context.createError({ message: result.msg ? `Skill Description - ${result.msg}` : 'Skill Description is invalid' })
  })
}, appConfig.formFieldDebounceInMs)

const prefixInvalidParagraphs = (value, prefix) => skillsDisplayService.addPrefixToApprovalJustification(props.skill, value, prefix)

let justificationValidator = string()
  .max(attributes.maxSelfReportMessageLength)
  .test('approvalJustification', (value, context) => !value?.trim() || validateJustification(value, context))
  .label('Justification')
if (props.isJustitificationRequired) {
  justificationValidator = justificationValidator.required()
}
const validationSchema = object({
  'justification': justificationValidator,
})
const { meta, handleSubmit, isSubmitting } = useForm({
  validationSchema: validationSchema,
  initialValues: { justification : ''}
})

const cancel = () => {
  emit('cancel');
}
const submit = handleSubmit(formValues => {
  emit('report-skill', formValues.justification);
})

</script>

<template>
  <Card>
    <template #content>
      <div
        :id="`reportSkillMsg-${skill.skillId}`"
        class="mb-2 skills-theme-primary-color"
        role="alert"
        data-cy="selfReportSkillMsg">
        ** Submit with {{ isJustitificationRequired ? 'a' : 'an' }}
        <b><span v-if="!isJustitificationRequired" class="text-muted">optional</span> justification</b> and it will enter an
        approval queue.
        <span v-if="!allowAttachments" class="mt-1 block">
          Attachment uploads are not available for cross-project approval requests.
        </span>
      </div>
      <markdown-editor class="form-text"
                       :id="`approvalRequiredMsg-${skill.skillId}`"
                       ref="approvalRequiredMsg"
                       :allow-attachments="allowAttachments"
                       :upload-url="`/api/projects/${skill.projectId}/skills/${skill.skillId}/upload`"
                       :allow-community-elevation="true"
                       :user-community="skill.selfReporting?.justificationCommunityDescriptor"
                       :prefix-invalid-paragraphs="prefixInvalidParagraphs"
                       data-cy="selfReportMsgInput"
                       :aria-describedby="`reportSkillMsg-${skill.skillId}`"
                       label="Justification"
                       name="justification"
                       :show-label="false"
                       :aria-label="isJustitificationRequired ? 'Optional request approval justification' : 'Required request approval justification'"
                       :placeholder="`Justification (${isJustitificationRequired ? 'required' : 'optional'})`"
                       :resizable="true"
                       :disable-ai-prompt="true"
                       aria-errormessage="approvalMessageError" />

      <div class="text-right mt-2">
        <SkillsButton
          label="Cancel"
          icon="fas fa-times-circle"
          outlined
          size="small"
          severity="warn"
          :disabled="isSubmitting"
          class="uppercase mr-1 skills-theme-btn"
          data-cy="selfReportApprovalCancelBtn"
          @click="cancel" />
        <SkillsButton
          label="Request"
          icon="fas fa-arrow-alt-circle-right"
          severity="success"
          size="small"
          outlined
          class="uppercase skills-theme-btn"
          @click="submit"
          data-cy="selfReportSubmitBtn"
          :disabled="!meta.valid || meta.pending || isSubmitting" />
      </div>
    </template>
  </Card>
</template>

<style scoped>

</style>
