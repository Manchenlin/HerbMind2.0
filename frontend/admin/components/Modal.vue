<template>
  <Teleport to="body">
    <div class="overlay" @click.self="emit('close')">
      <div class="modal" :style="width ? { width } : undefined" role="dialog" aria-modal="true">
        <div class="modal-h">
          <h3>{{ title }}</h3>
          <slot name="head" />
          <button class="x" type="button" title="关闭" @click="emit('close')">×</button>
        </div>
        <div class="modal-b">
          <slot />
        </div>
        <div class="modal-f">
          <slot name="footer">
            <button class="btn" type="button" @click="emit('close')">关闭</button>
          </slot>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
withDefaults(defineProps<{ title: string; width?: string }>(), { width: '' })
const emit = defineEmits<{ close: [] }>()
</script>
