<template>
  <div v-if="loading" class="state loading">
    <span class="spinner"></span>
    <span class="state-msg">加载中…</span>
  </div>
  <div v-else-if="error" class="state err">
    <div class="state-ico">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
        <path d="M10.4 3.9 3 17a1.6 1.6 0 0 0 1.4 2.4h15.2A1.6 1.6 0 0 0 21 17L13.6 3.9a1.6 1.6 0 0 0-2.8 0Z" />
        <path d="M12 8.6v4.6" />
        <circle cx="12" cy="16.6" r="0.9" fill="currentColor" stroke="none" />
      </svg>
    </div>
    <div class="state-msg">{{ error }}</div>
    <div v-if="traceId" class="state-trace mono">traceId {{ traceId }}</div>
    <div style="margin-top: 4px">
      <button class="btn sm" type="button" @click="emit('retry')">重试</button>
    </div>
  </div>
  <div v-else-if="empty" class="state">
    <div class="state-ico">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">
        <path d="M4 8.2 12 4l8 4.2v7.6L12 20l-8-4.2V8.2Z" />
        <path d="M4 8.2 12 12.4l8-4.2M12 12.4V20" />
      </svg>
    </div>
    <div class="state-msg">{{ emptyText }}</div>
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
