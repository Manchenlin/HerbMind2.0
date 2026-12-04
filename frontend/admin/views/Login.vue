<template>
  <div class="auth">
    <!-- 品牌侧：与学习者端登录页同构，深蓝渐变 + 同心圆装饰 -->
    <aside class="auth-brand">
      <div class="logo-lg">H</div>
      <h1>循门禁入库，<br />以底本立信。</h1>
      <p class="lede">
        HerbMind 内容治理台 —— 只接受「底本文件」这一个入口，
        切分、结构、性质、实体、出处、碰撞、质检七道门禁全过，内容才准入库。
      </p>
      <div class="feats">
        <div class="f"><span class="d"></span><span>书目审核 · 入库申请与驳回留痕</span></div>
        <div class="f"><span class="d"></span><span>底本导入 · 七项门禁报告逐条可溯</span></div>
        <div class="f"><span class="d"></span><span>治理闭环 · 缺口、冲突、抽样质检</span></div>
      </div>
    </aside>

    <!-- 表单侧 -->
    <main class="auth-form">
      <div class="inner">
        <span class="login-eyebrow"><span class="dot"></span>ADMIN CONSOLE</span>
        <h2 class="login-title">管理端登录</h2>
        <p class="login-sub">仅限「管理员」角色进入。学习者账号请走学习者端，两边令牌互不通用。</p>

        <div class="login-panel">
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
                <div v-if="hint" class="small" style="margin-top: 4px; opacity: 0.85">{{ hint }}</div>
              </div>
            </div>

            <button class="btn primary" type="submit" :disabled="loading">
              <span v-if="loading" class="spinner"></span>
              {{ loading ? '登录中…' : '进入管理端' }}
            </button>
          </form>
        </div>

        <p class="login-foot">
          联调默认账号 <span class="mono">admin / admin123</span>（由启动变量注入）<br />
          连续失败将锁定 15 分钟
        </p>
      </div>
    </main>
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
