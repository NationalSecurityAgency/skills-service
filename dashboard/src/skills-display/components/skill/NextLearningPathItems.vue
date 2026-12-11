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
import { computed } from 'vue'
import { useDependencyNavigation } from '@/common-components/dependency/UseDependencyNavigation.js'
import { useSkillsDisplayAttributesState } from '@/skills-display/stores/UseSkillsDisplayAttributesState.js'

const props = defineProps({
  nextAvailableItem: { type: Object, default: null },
})
const navigation = useDependencyNavigation()
const attributes = useSkillsDisplayAttributesState()
const nextItem = computed(() => props.nextAvailableItem?.achieved ? null : props.nextAvailableItem)
const nextRoute = computed(() => nextItem.value ? navigation.getRoute(nextItem.value, true) : null)
</script>

<template>
  <nav v-if="nextRoute"
       aria-label="Learning path shortcuts"
       class="min-w-0 text-left"
       data-cy="nextLearningPathHint">
    <router-link :to="nextRoute"
                 class="flex w-full min-w-0 items-center gap-2 rounded-lg py-1 sd-theme-primary-color no-underline! focus-visible:outline-2 focus-visible:outline-offset-2"
                 :aria-label="`Next in learning path, ${attributes.displayNameBySkillType(nextItem.type).toLowerCase()}: ${nextItem.name}`"
                 :data-cy="`nextLearningPathHintItem_${nextItem.skillId}`">
      <Avatar icon="fas fa-route"
              size="large"
              class="shrink-0 rounded-lg bg-violet-100 dark:bg-violet-950"
              :pt="{ icon: { class: 'text-violet-700 dark:text-violet-300' } }"
              aria-hidden="true" />
      <span class="min-w-0">
        <span class="block font-semibold">Up Next</span>
        <span class="mt-0.5 flex items-center gap-2 text-sm">
          <span class="min-w-0 break-words underline underline-offset-2">{{ nextItem.name }}</span>
          <i class="fas fa-arrow-right shrink-0" aria-hidden="true" />
        </span>
      </span>
    </router-link>
  </nav>
</template>
