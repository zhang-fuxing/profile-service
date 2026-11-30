/**
 * 目录写操作：上传文件与新建目录。
 *
 * 全部使用 fetch 提交 FormData（multipart/form-data），服务端成功返回 303 重定向到目录列表，
 * 失败返回统一 JSON 错误（ApiError），这里取 message 展示在工具栏下方。
 * 多文件按顺序逐个上传，避免单个请求体触发 gateway.max-body-bytes。
 */
(function () {
    'use strict';

    var section = document.querySelector('.tools');
    if (!section) {
        return;
    }
    var actionUrl = section.getAttribute('data-action-url') || window.location.pathname;
    var messageBox = document.getElementById('tool-message');
    var uploadForm = document.getElementById('upload-form');
    var uploadInput = document.getElementById('upload-input');
    var uploadButton = document.getElementById('upload-submit');
    var mkdirForm = document.getElementById('mkdir-form');
    var mkdirInput = document.getElementById('mkdir-name');

    function show(text, ok) {
        if (!messageBox) {
            return;
        }
        messageBox.textContent = text;
        messageBox.className = 'tool-message ' + (ok ? 'ok' : 'error');
        messageBox.hidden = false;
    }

    function postForm(formData) {
        return window.fetch(actionUrl, {
            method: 'POST',
            body: formData,
            credentials: 'same-origin',
            redirect: 'follow'
        }).then(function (response) {
            if (response.ok) {
                return null;
            }
            return response.text().then(function (text) {
                var message = '操作失败（HTTP ' + response.status + '）';
                try {
                    var data = JSON.parse(text);
                    message = data.message || data.code || message;
                } catch (ignored) {
                    // 非 JSON 错误体时保留状态码提示
                }
                throw new Error(message);
            });
        });
    }

    if (uploadForm) {
        uploadForm.addEventListener('submit', function (event) {
            event.preventDefault();
            var files = uploadInput && uploadInput.files ? Array.prototype.slice.call(uploadInput.files) : [];
            if (!files.length) {
                show('请选择要上传的文件', false);
                return;
            }
            uploadButton.disabled = true;
            var chain = Promise.resolve();
            files.forEach(function (file) {
                chain = chain.then(function () {
                    var data = new FormData();
                    data.append('action', 'upload');
                    data.append('file', file, file.name);
                    return postForm(data);
                });
            });
            chain.then(function () {
                window.location.reload();
            }).catch(function (error) {
                show(error.message, false);
                uploadButton.disabled = false;
            });
        });
    }

    if (mkdirForm) {
        mkdirForm.addEventListener('submit', function (event) {
            event.preventDefault();
            var name = mkdirInput ? mkdirInput.value.trim() : '';
            if (!name) {
                show('请输入目录名', false);
                return;
            }
            var data = new FormData();
            data.append('action', 'mkdir');
            data.append('name', name);
            postForm(data).then(function () {
                window.location.reload();
            }).catch(function (error) {
                show(error.message, false);
            });
        });
    }
})();
