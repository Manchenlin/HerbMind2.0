<template>
  <div class="v3-unit">
    <RouterLink class="btn ghost sm" to="/v3">← 书库</RouterLink>
    <div v-if="loading" class="muted">加载中…</div>
    <div v-else-if="error" class="err">{{ error }}</div>
    <template v-else-if="u">
      <h1 class="serif">{{ u.clauseNo ? `第 ${u.clauseNo} 条` : '原文单元' }}</h1>
      <p class="muted src">{{ u.source.bookTitle }} · {{ u.source.chapterTitle }}</p>
      <blockquote class="text">{{ u.displayText }}</blockquote>
      <div class="tags">
        <span v-if="u.sourceNature" class="chip">{{ u.sourceNature }}</span>
        <span v-for="m in u.mentions" :key="m.formulaId" class="chip clickable" @click="go(m.formulaId)">
          {{ m.name }}
        </span>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { unit, type Unit } from '@/api/v3/app'

const route = useRoute()
const router = useRouter()
const u = ref<Unit | null>(null)
const loading = ref(true)
const error = ref('')

function go(id: string) {
  router.push(`/v3/formula/${id}`)
}

onMounted(async () => {
  try {
    u.value = await unit(String(route.params.id))
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
})
</script>

<style scoped>
.v3-unit {
  max-width: 760px;
  margin: 0 auto;
  padding: 32px 24px 80px;
}
h1 {
  font-size: 28px;
  margin: 18px 0 6px;
}
.src {
  font-size: 12.5px;
  margin-bottom: 20px;
}
.text {
  font-family: "Noto Serif SC", serif;
  font-size: 17px;
  line-height: 2.1;
  border-left: 2px solid var(--primary);
  padding-left: 18px;
  margin: 0 0 20px;
}
.tags {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.err {
  color: var(--error);
}
</style>
