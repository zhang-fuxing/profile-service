import { h } from 'vue';
import { Modal } from 'ant-design-vue';

interface ConfirmOptions {
    title: string;
    message?: string;
    okText?: string;
    cancelText?: string;
    danger?: boolean;
}

/**
 * 确认框：走 Ant Design Vue 的 Modal.confirm，返回 Promise<boolean>。
 *
 * <p>对外签名和原来的自绘版本一致，调用方只需要 await 一个布尔值。
 * 正文按多行渲染（pre-wrap），删除目录这类提示里带路径，折行也看得清。</p>
 *
 * @param options 标题、正文、按钮文案；danger 为 true 时确定按钮变红
 * @returns 点了确定是 true，取消或关闭是 false
 */
export function confirmBox(options: ConfirmOptions): Promise<boolean> {
    return new Promise<boolean>((resolve) => {
        let settled = false;
        const done = (ok: boolean): void => {
            if (!settled) {
                settled = true;
                resolve(ok);
            }
        };
        Modal.confirm({
            title: options.title,
            content: options.message
                ? h(
                      'div',
                      { style: 'white-space: pre-wrap; line-height: 1.7; color: rgba(0,0,0,0.65)' },
                      options.message,
                  )
                : undefined,
            okText: options.okText || '确定',
            cancelText: options.cancelText || '取消',
            okButtonProps: options.danger ? { danger: true } : undefined,
            centered: true,
            maskClosable: false,
            onOk: () => done(true),
            onCancel: () => done(false),
        });
    });
}
