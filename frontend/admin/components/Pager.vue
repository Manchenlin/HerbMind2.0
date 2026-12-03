<template>
  <div class="row wrap" style="justify-content:flex-end;gap:10px;margin-top:12px">
    <span class="muted small">
      共 {{ total }} 条 · 第 {{ page }} / {{ pages }} 页
      <template v-if="size > 0">（每页 {{ size }}）</template>
    </span>
    <button class="btn sm" type="button" :disabled="page <= 1 || loading" @click="go(page - 1)">
      上一页
    </button>
    <button class="btn sm" type="button" :disabled="page >= pages || loading" @click="go(page + 1)">
      下一页
    </button>
    <select
      class="select"
      style="width: 92px; height: 28px; font-size: 12.5px"
      :value="size"
      :disabled="loading"
      @change="onSize"
    >
      <option v-for="s in sizes" :key="s" :value="s">每页 {{ s }}</option>
    </select>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'

const props = withDefaults(
  defineProps<{ page: number; size: number; total: number; loading?: boolean }>(),
  { loading: false }
)

const emit = defineEmits<{ 'update:page': [page: number]; 'update:size': [size: number] }>()

/** 审计与待校对项都规定 size ≤ 100 */
const sizes = [10, 20, 50, 100]

const pages = computed(() => Math.max(1, Math.ceil((props.total || 0) / (props.size || 20))))

function go(p: number) {
  const next = Math.min(Math.max(1, p), pages.value)
  if (next !== props.page) emit('update:page', next)
}

function onSize(e: Event) {
  emit('update:size', Number((e.target as HTMLSelectElement).value))
  emit('update:page', 1)
}
</script>
