<script setup lang="ts">
import { onMounted, ref } from 'vue';
import zhCN from 'ant-design-vue/es/locale/zh_CN';
import AppShell from '@/AppShell.vue';
import { connect, probeSession, session } from '@/stores/session';
import { loadRoots } from '@/stores/browse';

const keyInput = ref('');
const busy = ref(false);

async function doConnect(): Promise<void> {
    if (busy.value) {
        return;
    }
    busy.value = true;
    try {
        const ok = await connect(keyInput.value);
        if (ok) {
            keyInput.value = '';
            await loadRoots();
        }
    } finally {
        busy.value = false;
    }
}

onMounted(async () => {
    await probeSession();
    if (session.connected) {
        await loadRoots();
    }
});
</script>

<template>
    <a-config-provider :locale="zhCN">
        <div v-if="!session.checked" class="boot">
            <a-spin size="large" />
            <p>正在确认会话…</p>
        </div>

        <div v-else-if="!session.connected" class="login-page">
            <a-card class="login-card" :bordered="false">
                <div class="login-brand">
                    <div class="login-mark">📦</div>
                    <div>
                        <h1>文件传输 · 工作台</h1>
                        <p>填入 API Key 换一张票据</p>
                    </div>
                </div>
                <a-typography-paragraph type="secondary" class="login-tip">
                    Key 只用于这一次换取，不会落在页面或本地存储里。
                </a-typography-paragraph>
                <a-input-password
                    v-model:value="keyInput"
                    size="large"
                    placeholder="API Key"
                    autocomplete="off"
                    @press-enter="doConnect"
                />
                <a-button type="primary" size="large" block :loading="busy" style="margin-top: 12px" @click="doConnect">
                    连接
                </a-button>
                <a-alert
                    v-if="session.error"
                    type="error"
                    :message="session.error"
                    show-icon
                    style="margin-top: 12px"
                />
            </a-card>
        </div>

        <AppShell v-else />
    </a-config-provider>
</template>
