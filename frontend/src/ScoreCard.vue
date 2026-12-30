<script setup lang="ts">
import { dimensions, type Score } from './stream'
defineProps<{ score: Partial<Score> }>()
</script>
<template>
  <div class="ratings">
    <div v-for="[key, label] in dimensions" :key="key" class="rating">
      <div class="inline">
        <span>{{ label }}</span>
        <div>
          <strong>{{ score[key] ?? '…' }}</strong> / 10
        </div>
      </div>
      <div class="track"><div :style="{ width: (score[key] ?? 0) * 10 + '%' }"></div></div>
    </div>
  </div>
  <div class="advice">
    <h3>改进建议</h3>
    <p>{{ score.suggestion || '正在生成…' }}</p>
  </div>
</template>
