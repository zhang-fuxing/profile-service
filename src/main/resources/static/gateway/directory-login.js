/**
 * 目录登录：用服务端下发的 RSA 公钥（SPKI Base64）通过 WebCrypto 加密密码，
 * 只有密文会随表单提交，明文密码不会进入请求体、访问日志或请求录制。
 *
 * 依赖安全上下文（https 或 localhost）才有的 window.crypto.subtle；
 * 非安全上下文下不降级为明文提交，直接提示改用 https / localhost 访问。
 */
(function () {
    'use strict';

    var form = document.getElementById('login-form');
    if (!form) {
        return;
    }
    var publicKeyBase64 = form.getAttribute('data-public-key') || '';
    var algorithm = form.getAttribute('data-password-algorithm') || 'rsa-oaep-sha256';
    var passwordInput = document.getElementById('password');
    var cipherInput = document.getElementById('password-cipher');
    var algorithmInput = document.getElementById('password-algorithm');
    var submitButton = document.getElementById('login-submit');
    var messageBox = document.getElementById('login-message');

    function showError(text) {
        if (!messageBox) {
            return;
        }
        messageBox.textContent = text;
        messageBox.hidden = false;
    }

    function base64ToBytes(value) {
        var binary = window.atob(value);
        var bytes = new Uint8Array(binary.length);
        for (var i = 0; i < binary.length; i++) {
            bytes[i] = binary.charCodeAt(i);
        }
        return bytes;
    }

    function bytesToBase64(bytes) {
        var binary = '';
        for (var i = 0; i < bytes.length; i++) {
            binary += String.fromCharCode(bytes[i]);
        }
        return window.btoa(binary);
    }

    function cryptoAvailable() {
        return !!(window.crypto && window.crypto.subtle && window.TextEncoder);
    }

    if (!cryptoAvailable()) {
        showError('当前页面不是安全上下文，浏览器不会提供 WebCrypto；请通过 https 或 localhost 访问后再登录。');
        if (submitButton) {
            submitButton.disabled = true;
        }
        return;
    }

    form.addEventListener('submit', function (event) {
        event.preventDefault();
        if (messageBox) {
            messageBox.hidden = true;
        }
        var password = passwordInput ? passwordInput.value : '';
        if (!password) {
            showError('请输入密码');
            return;
        }
        if (submitButton) {
            submitButton.disabled = true;
        }
        window.crypto.subtle
            .importKey('spki', base64ToBytes(publicKeyBase64),
                { name: 'RSA-OAEP', hash: 'SHA-256' }, false, ['encrypt'])
            .then(function (key) {
                return window.crypto.subtle.encrypt(
                    { name: 'RSA-OAEP' }, key, new window.TextEncoder().encode(password));
            })
            .then(function (cipherBuffer) {
                cipherInput.value = bytesToBase64(new Uint8Array(cipherBuffer));
                algorithmInput.value = algorithm;
                passwordInput.value = '';
                form.submit();
            })
            .catch(function () {
                showError('密码加密失败，请刷新页面后重试');
                if (submitButton) {
                    submitButton.disabled = false;
                }
            });
    });
})();
