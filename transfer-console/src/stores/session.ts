import { reactive } from 'vue';
import { client, describeError } from '@/lib/sdk';
import { toast } from '@/lib/toast';

/**
 * 会话状态。
 *
 * <p>票据在 HttpOnly Cookie 里，前端拿不到也不需要拿；这里只保留「是否已连上」
 * 和主体信息，用来控制界面显隐。刷新页面后先探一次 sessionInfo，
 * 有票据就能直接接着用。</p>
 */
export const session = reactive({
    checked: false,
    connected: false,
    principal: '',
    admin: false,
    ttlSeconds: -1,
    error: '',
});

export async function probeSession(): Promise<void> {
    try {
        const info = await client.sessionInfo();
        apply(info);
    } catch {
        // 没票据是正常起点，不报错
        session.connected = false;
    } finally {
        session.checked = true;
    }
}

export async function connect(apiKey: string): Promise<boolean> {
    const key = apiKey.trim();
    if (!key) {
        session.error = '先填入 API Key';
        return false;
    }
    session.error = '';
    client.apiKey = key;
    try {
        const info = await client.createSession();
        apply(info);
        // 换到票据后立刻把 Key 从内存里抹掉，不留着
        client.apiKey = '';
        toast('ok', `已连接：${info.principal}`);
        return true;
    } catch (e) {
        client.apiKey = '';
        session.error = describeError(e);
        session.connected = false;
        return false;
    }
}

export async function logout(): Promise<void> {
    try {
        await client.destroySession();
    } catch {
        // 票据可能本来就过期了，退出失败不算问题
    }
    session.connected = false;
    session.principal = '';
    session.admin = false;
    session.ttlSeconds = -1;
}

function apply(info: { principal: string; admin: boolean; ttlSeconds: number }): void {
    session.connected = true;
    session.principal = info.principal;
    session.admin = info.admin;
    session.ttlSeconds = info.ttlSeconds;
}
