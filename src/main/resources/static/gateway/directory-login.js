/**
 * 目录登录：用服务端下发的 RSA 公钥（SPKI Base64）在浏览器端加密密码。
 *
 * 加密使用随应用一起托管的 node-forge 1.3.1（static/gateway/vendor/forge.min.js，BSD-3-Clause，
 * 许可证见同目录 forge.LICENSE.txt），算法为 RSA-OAEP + SHA-256（摘要与 MGF1 都用 SHA-256），
 * 与服务端 DirectoryAuthService 的解密参数一致。这里刻意不使用 WebCrypto：
 * crypto.subtle 只在 https / localhost 等安全上下文可用，内网 http 访问时会缺失。
 *
 * 只有密文会随表单提交，明文密码不会进入请求体、访问日志或请求录制。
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

    function disableSubmit(disabled) {
        if (submitButton) {
            submitButton.disabled = disabled;
        }
    }

    if (!window.forge) {
        showError('前端加密库未加载成功，请刷新页面重试。');
        disableSubmit(true);
        return;
    }

    function encryptPassword(password) {
        var publicKey = window.forge.pki.publicKeyFromAsn1(
            window.forge.asn1.fromDer(window.forge.util.decode64(publicKeyBase64)));
        var cipher = publicKey.encrypt(window.forge.util.encodeUtf8(password), 'RSA-OAEP', {
            md: window.forge.md.sha256.create(),
            mgf1: { md: window.forge.md.sha256.create() }
        });
        return window.forge.util.encode64(cipher);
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
        disableSubmit(true);
        try {
            cipherInput.value = encryptPassword(password);
            algorithmInput.value = algorithm;
            passwordInput.value = '';
            form.submit();
        } catch (error) {
            showError('密码加密失败，请刷新页面后重试');
            disableSubmit(false);
        }
    });
})();
