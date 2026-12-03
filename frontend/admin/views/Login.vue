<template>
  <div class="login-wrap">
    <div class="login-card">
      <div class="brand">
        <div class="mark">H</div>
        <div>
          <div class="t">HerbMind 管理端</div>
          <div class="s">内容治理 · 导入 · 审计</div>
        </div>
      </div>

      <form @submit.prevent="submit">
        <div class="field">
          <label for="acc">管理员账号</label>
          <input
            id="acc"
            v-model.trim="account"
            class="input"
            autocomplete="username"
            placeholder="请输入管理员账号"
            :disabled="loading"
          />
        </div>
        <div class="field">
          <label for="pwd">口令</label>
          <input
            id="pwd"
            v-model="password"
            class="input"
            type="password"
            autocomplete="current-password"
            placeholder="请输入口令"
            :disabled="loading"
          />
        </div>

        <div v-if="error" class="note err">
          <span class="i">!</span>
          <div>
            {{ error }}
            <div v-if="hint" class="small" style="margin-top:4px;opacity:0.85">{{ hint }}</div>
          </div>
        </div>

        <button class="btn primary" type="submit" :disabled="loading">
          <span v-if="loading" class="spinner"></span>
          {{ loading ? '登录中…' : '登录管理端' }}
        </button>
      </form>

      <p class="small muted" style="margin:16px 0 0;line-height:1.7">
        只接受「管理员」角色。学习者账号请走学习者端，<br />
        两边账号与令牌互不通用。
      </p>
      <p class="small muted mono" style="margin:6px 0 0">
        联调默认 admin / admin123（由启动变量注入）
      </p>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { ApiError, ERR } from '../api/client'
import { login } from '../api/admin'
import { toastOk } from '../lib/toast'

const emit = defineEmits<{ done: [] }>()

const account = ref('')
const password = ref('')
const loading = ref(false)
const error = ref('')
const hint = ref('')

async function submit() {
  error.value = ''
  hint.value = ''
  if (!account.value || !password.value) {
    error.value = '账号与口令不能为空'
    hint.value = '后端会返回 1001，这里先拦一道'
    return
  }
  loading.value = true
  try {
    const res = await login(account.value, password.value)
    if (res.user.role !== '管理员') {
      error.value = `该账号角色是「${res.user.role}」，不能进入管理端`
      return
    }
    toastOk(`欢迎，${res.user.account}`)
    emit('done')
  } catch (e) {
    const err = e as ApiError
    error.value = err.message || '登录失败'
    if (err.code === ERR.UNAUTHORIZED) {
      hint.value = '账号不存在、口令错误，或该账号不是管理员'
    } else if (err.code === ERR.BAD_STATE) {
      hint.value = '账号连续失败已锁定 15 分钟'
    } else if (err.code === ERR.PARAM) {
      hint.value = '账号或口令为空'
    }
  } finally {
    loading.value = false
  }
}
</script>
