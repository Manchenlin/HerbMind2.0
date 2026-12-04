<template>
  <div class="v3-login">
    <div class="card">
      <p class="kicker">HERBMIND · 新后端</p>
      <h1 class="serif">{{ panel === 'login' ? '登录' : '注册' }}</h1>
      <p class="muted sub">
        {{ panel === 'login' ? '用学习账号进入书库与阅读。' : '注册后立即进入，账号 3～30 位，密码至少 6 位。' }}
      </p>

      <div class="tabs">
        <button :class="{ on: panel === 'login' }" @click="panel = 'login'">登录</button>
        <button :class="{ on: panel === 'register' }" @click="panel = 'register'">注册</button>
      </div>

      <label class="fld">
        <span>账号</span>
        <input v-model="account" class="input" placeholder="learner01" autocomplete="username" />
      </label>
      <label class="fld">
        <span>密码</span>
        <input v-model="password" class="input" type="password" placeholder="至少 6 位" autocomplete="current-password" />
      </label>
      <label v-if="panel === 'register'" class="fld">
        <span>确认密码</span>
        <input v-model="confirm" class="input" type="password" placeholder="再输一次" autocomplete="new-password" />
      </label>

      <p v-if="error" class="err">{{ error }}</p>

      <button class="btn primary" :disabled="loading" @click="submit">
        {{ loading ? '处理中…' : panel === 'login' ? '登录' : '注册并进入' }}
      </button>

      <p class="muted small">
        演示管理员：<code>admin / admin123456</code><br />
        管理员账号请从登录入口进来，系统会自动切到管理端鉴权。
      </p>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { login, register } from '@/api/v3/app'

const router = useRouter()
const panel = ref<'login' | 'register'>('login')
const account = ref('')
const password = ref('')
const confirm = ref('')
const loading = ref(false)
const error = ref('')

async function submit() {
  error.value = ''
  const a = account.value.trim()
  if (!a || !password.value) {
    error.value = '请输入账号和密码'
    return
  }
  if (panel.value === 'register') {
    if (password.value.length < 6) {
      error.value = '密码至少 6 位'
      return
    }
    if (password.value !== confirm.value) {
      error.value = '两次输入的密码不一致'
      return
    }
  }
  loading.value = true
  try {
    if (panel.value === 'login') await login(a, password.value)
    else await register(a, password.value)
    router.push('/')
  } catch (e) {
    error.value = e instanceof Error ? e.message : '操作失败'
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.v3-login {
  min-height: 86vh;
  display: grid;
  place-items: center;
  padding: 40px 20px;
}
.card {
  width: min(440px, 100%);
  padding: 32px;
}
.kicker {
  font-size: 11px;
  letter-spacing: 0.22em;
  color: var(--text-3);
  margin-bottom: 12px;
}
h1 {
  font-size: 30px;
}
.sub {
  margin-top: 8px;
  font-size: 13px;
}
.tabs {
  display: flex;
  gap: 4px;
  margin: 20px 0 4px;
  background: var(--surface-2);
  padding: 3px;
  border-radius: 10px;
  width: fit-content;
}
.tabs button {
  border: none;
  background: transparent;
  padding: 6px 18px;
  border-radius: 8px;
  font-size: 13px;
  color: var(--text-2);
  cursor: pointer;
}
.tabs button.on {
  background: var(--surface);
  color: var(--text);
  font-weight: 600;
  box-shadow: var(--shadow-1);
}
.fld {
  display: block;
  margin: 16px 0 0;
}
.fld span {
  display: block;
  font-size: 12px;
  color: var(--text-2);
  margin-bottom: 6px;
}
.err {
  margin-top: 14px;
  color: var(--error);
  font-size: 13px;
}
.btn {
  width: 100%;
  margin-top: 20px;
  justify-content: center;
}
.small {
  margin-top: 16px;
  font-size: 12px;
  line-height: 1.8;
}
</style>
