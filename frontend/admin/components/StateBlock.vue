<template>
  <div v-if="loading" class="state">
    <span class="spinner"></span> 加载中…
  </div>
  <div v-else-if="error" class="state err">
    <div class="big">!</div>
    {{ error }}
    <div v-if="traceId" class="small mono" style="margin-top:6px;opacity:0.75">traceId {{ traceId }}</div>
    <div style="margin-top:12px">
      <button class="btn sm" type="button" @click="emit('retry')">重试</button>
    </div>
  </div>
  <div v-else-if="empty" class="state">
    <div class="big">∅</div>
    {{ emptyText }}
    <slot name="empty" />
  </div>
  <slot v-else />
</template>

<script setup lang="ts">
withDefaults(
  defineProps<{
    loading?: boolean
    error?: string
    traceId?: string
    empty?: boolean
    emptyText?: string
  }>(),
  { loading: false, error: '', traceId: '', empty: false, emptyText: '暂无数据' }
)
const emit = defineEmits<{ retry: [] }>()
</script>
