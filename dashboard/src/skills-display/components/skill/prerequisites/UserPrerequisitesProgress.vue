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
import VerticalProgressBar from '@/skills-display/components/progress/VerticalProgressBar.vue'

const props = defineProps({
  dependencies: {
    type: Array,
    required: true
  }
})

const prerequisiteStatuses = computed(() => {
  const statuses = new Map()
  for (const { dependsOn, achieved } of props.dependencies) {
    if (!dependsOn) continue
    const key = JSON.stringify([dependsOn.projectId, dependsOn.skillId])
    if (!statuses.has(key)) statuses.set(key, achieved)
  }
  return [...statuses.values()]
})
const knownStatuses = computed(() => prerequisiteStatuses.value.filter((status) => status != null))
const unavailable = computed(() => prerequisiteStatuses.value.length - knownStatuses.value.length)
const percentComplete = computed(() => knownStatuses.value.length
  ? Math.floor(knownStatuses.value.filter((status) => status === true).length / knownStatuses.value.length * 100)
  : null)
</script>

<template>
  <div class="" data-cy="depsProgress">
    <div class="flex text-sm w-min-14rem items-center pb-1">
      <div class="flex-1">
        <Tag data-cy="numDeps" severity="info">{{ prerequisiteStatuses.length }}</Tag>
        Prerequisites
      </div>
      <div v-if="percentComplete !== null" data-cy="depsPercentComplete">
        {{ percentComplete }}%
      </div>
    </div>
    <vertical-progress-bar v-if="percentComplete !== null" :total-progress="percentComplete" :bar-size="5" />
    <p v-if="unavailable" class="mt-1 text-sm sd-theme-primary-color" data-cy="depsProgressUnavailable">
      Progress unavailable for {{ unavailable }} {{ unavailable === 1 ? 'prerequisite' : 'prerequisites' }}.
    </p>
  </div>
</template>

<style scoped>

</style>
