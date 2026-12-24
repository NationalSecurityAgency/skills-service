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
import AchievementDate from '@/skills-display/components/skill/AchievementDate.vue'
import NextLearningPathItems from '@/skills-display/components/skill/NextLearningPathItems.vue'

defineProps({
  date: { type: [String, Number, Date], default: null },
  mostRecentlyPerformedOn: { type: [String, Number, Date], default: null },
  nextAvailableItem: { type: Object, default: null },
})
</script>

<template>
  <div v-if="date || nextAvailableItem"
       class="mt-2 flex flex-wrap items-center justify-between gap-x-6 gap-y-3"
       data-cy="achievementAndNextStep">
    <!-- Spare space stays with the date; a wrapped next step expands to the full row. -->
    <AchievementDate v-if="date" :date="date" :most-recently-performed-on="mostRecentlyPerformedOn" class="grow-[9999]" />
    <div v-if="nextAvailableItem" class="min-w-0 max-w-full grow">
      <NextLearningPathItems :next-available-item="nextAvailableItem" />
    </div>
  </div>
</template>
