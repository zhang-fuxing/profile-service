<script setup lang="ts">
/**
 * 顶部导航：三个页面 + 健康状态。
 * 健康信息由 App 统一拉取后透传，避免每页各打一次 /health。
 */
defineProps<{ health: { endpointCount: number; routeCount: number; uptimeSeconds: number } | null }>();

const emit = defineEmits<{ 'request-token': []; settings: []; refresh: []; logout: [] }>();
</script>

<template>
  <header>
    <h1>配置化接口服务 · 管理控制台</h1>
    <nav class="nav">
      <router-link to="/endpoints" active-class="active">接口概览</router-link>
      <router-link to="/requests" active-class="active">请求记录</router-link>
      <router-link to="/config" active-class="active">配置文件</router-link>
    </nav>
    <span class="pill" :class="{ down: !health }" @click="emit('refresh')">
      <span class="dot"></span>
      <span v-if="health">UP · {{ health.endpointCount }} 接口 · 运行 {{ health.uptimeSeconds }}s</span>
      <span v-else>DOWN</span>
    </span>
    <span class="spacer"></span>
    <button class="ghost" type="button" title="后端地址不对时在这里改" @click="emit('settings')">连接设置</button>
    <button class="ghost" type="button" @click="emit('request-token')">填写令牌</button>
    <button class="ghost" type="button" @click="emit('logout')">退出登录</button>
  </header>
</template>
