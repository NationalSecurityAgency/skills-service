/*
Copyright 2026 SkillTree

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
import { computed, onMounted, ref } from 'vue'
import SlidesService from '@/components/slides/SlidesService.js'
import VideoService from '@/components/video/VideoService.js'

const model = defineModel({ default: () => ({}) })
const props = defineProps({
  skillContext: { type: Object, required: true },
  disabled: { type: Boolean, default: false },
})
const emit = defineEmits(['loading'])
const loading = ref(true)
const slides = ref(null)
const video = ref(null)
const slidesFailed = ref(false)
const videoFailed = ref(false)
const selected = ref([])
const pdfUuid = computed(() => slides.value?.isInternallyHosted ? slides.value.internallyHostedAttachmentUuid : null)
const options = computed(() => [
  { id: 'pdf', label: 'Slides / PDF', available: !!pdfUuid.value,
    reason: slidesFailed.value ? 'Could not load PDF settings.' : slides.value?.url && !pdfUuid.value
      ? 'External PDF links are not supported. Upload a PDF to use it as a reference.' : 'No uploaded PDF configured.' },
  { id: 'captions', label: 'Video captions', available: !!video.value?.captions?.trim(),
    reason: videoFailed.value ? 'Could not load video settings.' : 'No saved video captions.' },
  { id: 'transcript', label: 'Video transcript', available: !!video.value?.transcript?.trim(),
    reason: videoFailed.value ? 'Could not load video settings.' : 'No saved video transcript.' },
])
const updateSelection = () => {
  const request = {}
  if (selected.value.includes('pdf')) request.attachmentUuids = [pdfUuid.value]
  if (selected.value.includes('captions') || selected.value.includes('transcript')) {
    request.skillContext = {
      ...props.skillContext,
      includeVideoCaptions: selected.value.includes('captions'),
      includeVideoTranscript: selected.value.includes('transcript'),
    }
  }
  model.value = request
}
onMounted(async () => {
  emit('loading', true)
  const { projectId, skillId } = props.skillContext
  await Promise.allSettled([
    SlidesService.getSkillSettings(projectId, skillId, { handleError: false }).then((result) => { slides.value = result })
      .catch(() => { slidesFailed.value = true }),
    VideoService.getVideoSettings(projectId, skillId, true, { handleError: false }).then((result) => { video.value = result })
      .catch(() => { videoFailed.value = true }),
  ])
  loading.value = false
  emit('loading', false)
})
</script>

<template>
  <fieldset class="border border-surface rounded-lg p-3 mb-3" data-cy="aiSkillContext" :aria-busy="loading">
    <legend class="font-semibold px-1">Skill references (optional)</legend>
    <p v-if="loading" role="status" data-cy="aiContextLoading">Loading saved skill references…</p>
    <template v-else>
      <p class="mb-2">Selected references are sent to the assistant with each request in this conversation.</p>
      <div class="flex flex-col gap-2">
        <div v-for="option in options" :key="option.id" class="flex flex-wrap items-center gap-2">
          <Checkbox v-model="selected" :input-id="`aiContext-${option.id}`" :value="option.id"
                    :disabled="disabled || !option.available" :data-cy="`aiContext-${option.id}`"
                    :aria-describedby="!option.available ? `aiContextReason-${option.id}` : undefined"
                    @change="updateSelection" />
          <label :for="`aiContext-${option.id}`">{{ option.label }}</label>
          <span v-if="!option.available" :id="`aiContextReason-${option.id}`" class="text-sm">{{ option.reason }}</span>
          <span v-else-if="option.id === 'pdf'" class="text-sm">{{ slides.internallyHostedFileName }}</span>
        </div>
      </div>
      <p v-if="disabled" class="mt-2 text-sm">References are fixed for this conversation. Reopen the assistant to change them.</p>
    </template>
  </fieldset>
</template>
