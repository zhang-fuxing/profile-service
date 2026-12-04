/**
 * 目录写操作：上传文件与新建目录。
 *
 * 上传和新建目录都收在工具栏按钮后面，点按钮弹出 <dialog>，页面不再常驻写操作面板。
 *
 * 上传支持三种入口，最终都汇入同一个待上传队列：
 * 1. 在对话框里点击拖拽区选择文件；
 * 2. 把文件拖进对话框（拖到页面任意位置会自动打开对话框）；
 * 3. 在页面上按 Ctrl+V 粘贴剪贴板里的文件（截图会按时间戳自动命名）。
 *
 * 全部使用 fetch 提交 FormData（multipart/form-data），服务端成功返回 303 重定向到目录列表，
 * 失败返回统一 JSON 错误（ApiError），这里取 message 展示在对话框内。
 * 多文件按顺序逐个上传，避免单个请求体触发 gateway.max-body-bytes。
 */
(function () {
    'use strict';

    var wrap = document.querySelector('.wrap');
    var actionUrl = (wrap && wrap.getAttribute('data-action-url')) || window.location.pathname;

    var uploadForm = document.getElementById('upload-form');
    var uploadDialog = document.getElementById('upload-dialog');
    var uploadOpenButton = document.getElementById('upload-open');
    var dropzone = document.getElementById('upload-dropzone');
    var uploadInput = document.getElementById('upload-input');
    var uploadButton = document.getElementById('upload-submit');
    var uploadCancel = document.getElementById('upload-cancel');
    var clearButton = document.getElementById('upload-clear');
    var queueList = document.getElementById('upload-queue');
    var uploadMessage = document.getElementById('upload-message');
    var progressLabel = document.getElementById('upload-progress');

    var mkdirForm = document.getElementById('mkdir-form');
    var mkdirDialog = document.getElementById('mkdir-dialog');
    var mkdirOpenButton = document.getElementById('mkdir-open');
    var mkdirInput = document.getElementById('mkdir-name');
    var mkdirMessage = document.getElementById('mkdir-message');
    var mkdirSubmit = document.getElementById('mkdir-submit');
    var mkdirCancel = document.getElementById('mkdir-cancel');

    var maxUploadBytes = uploadForm
        ? (parseInt(uploadForm.getAttribute('data-max-upload-bytes') || '0', 10) || 0)
        : 0;
    // 服务端配了 directory.transfer 且传输模块在线时，走分片上传；否则沿用整文件流式上传
    var chunkUpload = uploadForm ? uploadForm.getAttribute('data-chunk-upload') === 'true' : false;
    var chunkBytes = uploadForm
        ? (parseInt(uploadForm.getAttribute('data-chunk-size') || '0', 10) || 8 * 1024 * 1024)
        : 8 * 1024 * 1024;
    var chunkBaseUrl = uploadForm ? (uploadForm.getAttribute('data-chunk-url') || '') : '';
    var chunkDir = uploadForm ? (uploadForm.getAttribute('data-chunk-dir') || '') : '';
    var endpointId = uploadForm ? (uploadForm.getAttribute('data-endpoint-id') || '') : '';
    var queue = [];
    var uploading = false;
    var creating = false;

    function show(box, text, ok) {
        if (!box) {
            return;
        }
        box.textContent = text;
        box.className = 'tool-message ' + (ok ? 'ok' : 'error');
        box.hidden = false;
    }

    function clearMessage(box) {
        if (box) {
            box.hidden = true;
            box.textContent = '';
        }
    }

    function openDialog(dialog) {
        if (!dialog || dialog.open) {
            return;
        }
        if (typeof dialog.showModal === 'function') {
            dialog.showModal();
        } else {
            dialog.setAttribute('open', '');
        }
    }

    function closeDialog(dialog) {
        if (!dialog || !dialog.open) {
            return;
        }
        if (typeof dialog.close === 'function') {
            dialog.close();
        } else {
            dialog.removeAttribute('open');
        }
    }

    /** 点遮罩（dialog 自身区域）关闭，点内容不关闭。 */
    function bindBackdrop(dialog) {
        if (!dialog) {
            return;
        }
        dialog.addEventListener('click', function (event) {
            if (event.target === dialog) {
                closeDialog(dialog);
            }
        });
    }

    function formatSize(bytes) {
        if (!bytes && bytes !== 0) {
            return '—';
        }
        var units = ['B', 'KB', 'MB', 'GB', 'TB'];
        var value = bytes;
        var index = 0;
        while (value >= 1024 && index < units.length - 1) {
            value = value / 1024;
            index++;
        }
        var text = index === 0 ? String(Math.round(value)) : value.toFixed(value >= 10 ? 0 : 1);
        return text + ' ' + units[index];
    }

    /** 与服务端 DirectoryRenderer 的命名规则保持一致的本地预清洗，服务端仍会再校验一次。 */
    function sanitizeName(name) {
        var cleaned = String(name || '')
            .replace(/[\u0000-\u001f\u007f]/g, '')
            .replace(/[\/\\:*?"<>|]/g, '_')
            .replace(/^[\s.]+/, '')
            .replace(/[\s.]+$/, '');
        return cleaned || 'file';
    }

    function imageExtension(type) {
        switch (type) {
            case 'image/jpeg':
                return 'jpg';
            case 'image/gif':
                return 'gif';
            case 'image/webp':
                return 'webp';
            case 'image/svg+xml':
                return 'svg';
            default:
                return 'png';
        }
    }

    function pad(value) {
        return value < 10 ? '0' + value : String(value);
    }

    /** 剪贴板里的截图往往叫 image.png 或没有名字，这里按时间戳重命名，避免互相覆盖。 */
    function nameForPastedFile(file) {
        var hasName = file.name && file.name !== 'image.png' && file.name !== 'blob';
        if (hasName) {
            return sanitizeName(file.name);
        }
        var now = new Date();
        var stamp = ''
            + now.getFullYear() + pad(now.getMonth() + 1) + pad(now.getDate())
            + '-' + pad(now.getHours()) + pad(now.getMinutes()) + pad(now.getSeconds());
        var type = file.type || '';
        var ext = type.indexOf('image/') === 0 ? imageExtension(type) : 'bin';
        return 'paste-' + stamp + '.' + ext;
    }

    function renderQueue() {
        if (!queueList || !uploadButton) {
            return;
        }
        queueList.textContent = '';
        queue.forEach(function (item, index) {
            var row = document.createElement('li');
            var name = document.createElement('span');
            name.className = 'qname';
            name.textContent = item.name;
            name.title = item.name;
            var size = document.createElement('span');
            size.className = 'qsize';
            size.textContent = formatSize(item.file.size);
            var remove = document.createElement('button');
            remove.type = 'button';
            remove.className = 'qdel';
            remove.setAttribute('aria-label', '移除 ' + item.name);
            remove.textContent = '✕';
            remove.disabled = uploading;
            remove.addEventListener('click', function () {
                queue.splice(index, 1);
                renderQueue();
            });
            row.appendChild(name);
            row.appendChild(size);
            row.appendChild(remove);
            queueList.appendChild(row);
        });
        queueList.hidden = queue.length === 0;
        if (clearButton) {
            clearButton.hidden = queue.length === 0 || uploading;
        }
        uploadButton.disabled = uploading || queue.length === 0;
        uploadButton.textContent = uploading
            ? '上传中…'
            : (queue.length > 1 ? '上传 ' + queue.length + ' 个文件' : '上传');
    }

    /** 把 File 列表加进队列；粘贴来源会按时间戳重命名截图，其余按原文件名清洗。 */
    function addFiles(fileList, fromPaste) {
        if (!uploadForm) {
            return;
        }
        openDialog(uploadDialog);
        if (uploading) {
            show(uploadMessage, '正在上传，请稍候再添加文件', false);
            return;
        }
        var added = 0;
        var skippedSize = 0;
        var skippedDuplicate = 0;
        Array.prototype.slice.call(fileList || []).forEach(function (file) {
            if (!file) {
                return;
            }
            if (maxUploadBytes > 0 && file.size > maxUploadBytes) {
                skippedSize++;
                return;
            }
            var name = fromPaste ? nameForPastedFile(file) : sanitizeName(file.name);
            var duplicate = queue.some(function (item) {
                return item.name === name && item.file.size === file.size;
            });
            if (duplicate) {
                skippedDuplicate++;
                return;
            }
            queue.push({name: name, file: file});
            added++;
        });
        renderQueue();
        if (added > 0) {
            clearMessage(uploadMessage);
        }
        var notes = [];
        if (skippedSize > 0) {
            notes.push(skippedSize + ' 个文件超过单文件上限 ' + formatSize(maxUploadBytes));
        }
        if (skippedDuplicate > 0) {
            notes.push(skippedDuplicate + ' 个同名文件已在队列中');
        }
        if (notes.length > 0) {
            show(uploadMessage, notes.join('；') + (added > 0 ? '，其余已加入队列' : ''), false);
        }
    }

    function errorOf(response) {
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
    }

    function postForm(body) {
        return window.fetch(actionUrl, {
            method: 'POST',
            body: body,
            credentials: 'same-origin',
            redirect: 'follow'
        }).then(function (response) {
            return response.ok ? null : errorOf(response);
        });
    }

    /**
     * 上传走原始字节流（?action=upload&filename=...，body 就是文件），
     * 服务端边收边写盘，不再受 gateway.max-body-bytes 限制，大文件也能传。
     */
    function postFile(item) {
        var separator = actionUrl.indexOf('?') >= 0 ? '&' : '?';
        var url = actionUrl + separator + 'action=upload&filename=' + encodeURIComponent(item.name);
        return window.fetch(url, {
            method: 'POST',
            body: item.file,
            credentials: 'same-origin',
            redirect: 'follow'
        }).then(function (response) {
            return response.ok ? null : errorOf(response);
        }).catch(function (error) {
            if (error instanceof TypeError) {
                throw new Error('连接被中断：' + item.name
                        + ' 可能超过服务端上限，或被反向代理拦截（nginx 需调整 client_max_body_size）');
            }
            throw error;
        });
    }

    /**
     * 分片上传：文件切成固定大小，逐片 POST 给网关，网关在同一进程内写进传输模块。
     *
     * <p>用到的是传输模块的能力，但凭据不暴露给浏览器：目录页的会话（或公开可写策略）
     * 由网关判定，网关再用内部 Bean 调存储层，所以这里不需要 transfer 的 API Key。</p>
     *
     * <p>断点续传靠 init 返回的 {@code uploaded} 分片号：刷新页面后重新选同一个文件，
     * 只会补传缺的那几片。</p>
     */
    function postChunks(item) {
        var initUrl = chunkBaseUrl + '/init?endpoint=' + encodeURIComponent(endpointId)
                + '&dir=' + encodeURIComponent(chunkDir)
                + '&filename=' + encodeURIComponent(item.name)
                + '&size=' + item.file.size;
        return window.fetch(initUrl, {
            method: 'POST',
            credentials: 'same-origin'
        }).then(function (response) {
            return response.ok ? response.json() : errorOf(response);
        }).then(function (info) {
            if (info.skipped && info.fileId) {
                reportChunkProgress(item, item.file.size, item.file.size);
                return null;
            }
            var cell = info.chunkSize > 0 ? info.chunkSize : chunkBytes;
            var uploaded = {};
            (info.uploaded || []).forEach(function (index) {
                uploaded[index] = true;
            });
            var sent = 0;
            Object.keys(uploaded).forEach(function (index) {
                sent += Math.max(0, Math.min(cell, item.file.size - index * cell));
            });
            reportChunkProgress(item, sent, item.file.size);

            var chain = Promise.resolve();
            for (var index = 0; index < info.chunkCount; index++) {
                if (uploaded[index]) {
                    continue;
                }
                chain = chain.then(uploadChunk(info.uploadId, index, item, cell, function (bytes) {
                    sent += bytes;
                    reportChunkProgress(item, sent, item.file.size);
                }));
            }
            return chain.then(function () {
                var completeUrl = chunkBaseUrl + '/complete?endpoint=' + encodeURIComponent(endpointId)
                        + '&uploadId=' + encodeURIComponent(info.uploadId);
                return window.fetch(completeUrl, {
                    method: 'POST',
                    credentials: 'same-origin'
                }).then(function (response) {
                    return response.ok ? response.json() : errorOf(response);
                });
            });
        });
    }

    /** 传一片；失败时由浏览器断线重试兜底，服务端已收的片由 uploaded 记录 */
    function uploadChunk(uploadId, index, item, cell, onBytes) {
        return function () {
            var start = index * cell;
            var end = Math.min(item.file.size, start + cell);
            var blob = item.file.slice(start, end);
            var url = chunkBaseUrl + '/chunk?endpoint=' + encodeURIComponent(endpointId)
                    + '&uploadId=' + encodeURIComponent(uploadId) + '&index=' + index;
            return window.fetch(url, {
                method: 'POST',
                body: blob,
                credentials: 'same-origin'
            }).then(function (response) {
                if (!response.ok) {
                    return errorOf(response);
                }
                onBytes(end - start);
                return null;
            }).catch(function (error) {
                if (error instanceof TypeError) {
                    throw new Error('分片上传被中断：' + item.name + ' 第 ' + (index + 1) + ' 片');
                }
                throw error;
            });
        };
    }

    function reportChunkProgress(item, sent, total) {
        if (!progressLabel) {
            return;
        }
        var percent = total > 0 ? Math.floor((sent * 100) / total) : 0;
        progressLabel.textContent = '正在上传 ' + item.name + ' ' + percent + '%（'
                + formatSize(sent) + ' / ' + formatSize(total) + '）';
    }

    function uploadQueue() {
        if (!uploadForm || uploading || queue.length === 0) {
            return;
        }
        var total = queue.length;
        uploading = true;
        if (uploadCancel) {
            uploadCancel.disabled = true;
        }
        renderQueue();
        var chain = Promise.resolve();
        var done = 0;
        queue.forEach(function (item) {
            chain = chain.then(function () {
                if (progressLabel) {
                    progressLabel.textContent = '正在上传 ' + (done + 1) + '/' + total + '：' + item.name;
                }
                return (chunkUpload ? postChunks(item) : postFile(item)).then(function () {
                    done++;
                });
            });
        });
        chain.then(function () {
            uploading = false;
            if (progressLabel) {
                progressLabel.textContent = '已上传 ' + total + ' 个文件';
            }
            window.location.reload();
        }).catch(function (error) {
            uploading = false;
            // 失败的条目留在队列里，便于重试
            queue = queue.slice(done);
            if (uploadCancel) {
                uploadCancel.disabled = false;
            }
            renderQueue();
            if (progressLabel) {
                progressLabel.textContent = done > 0 ? '已上传 ' + done + '/' + total + '，其余未完成' : '';
            }
            show(uploadMessage, error.message, false);
        });
    }

    if (uploadForm) {
        bindBackdrop(uploadDialog);

        if (uploadOpenButton) {
            uploadOpenButton.addEventListener('click', function () {
                openDialog(uploadDialog);
            });
        }

        uploadInput.addEventListener('change', function () {
            addFiles(uploadInput.files, false);
            // 清空原生选择，保证再次选择同一个文件也能触发 change
            uploadInput.value = '';
        });

        uploadForm.addEventListener('submit', function (event) {
            event.preventDefault();
            if (!queue.length) {
                show(uploadMessage, '请选择要上传的文件', false);
                return;
            }
            uploadQueue();
        });

        if (uploadCancel) {
            uploadCancel.addEventListener('click', function () {
                closeDialog(uploadDialog);
            });
        }

        if (clearButton) {
            clearButton.addEventListener('click', function () {
                if (uploading) {
                    return;
                }
                queue = [];
                renderQueue();
                if (progressLabel) {
                    progressLabel.textContent = '';
                }
                clearMessage(uploadMessage);
            });
        }

        if (dropzone) {
            ['dragenter', 'dragover'].forEach(function (type) {
                dropzone.addEventListener(type, function (event) {
                    event.preventDefault();
                    event.stopPropagation();
                    if (event.dataTransfer) {
                        event.dataTransfer.dropEffect = 'copy';
                    }
                    dropzone.classList.add('dragover');
                });
            });
            ['dragleave', 'dragend'].forEach(function (type) {
                dropzone.addEventListener(type, function (event) {
                    event.preventDefault();
                    // 只在真正离开拖拽区时去掉高亮，子元素间移动不闪烁
                    if (event.target === dropzone || !dropzone.contains(event.relatedTarget)) {
                        dropzone.classList.remove('dragover');
                    }
                });
            });
            dropzone.addEventListener('drop', function (event) {
                event.preventDefault();
                event.stopPropagation();
                dropzone.classList.remove('dragover');
                if (event.dataTransfer && event.dataTransfer.files && event.dataTransfer.files.length) {
                    addFiles(event.dataTransfer.files, false);
                }
            });
        }

        // 拖到页面其它位置时不打开文件，直接弹出上传对话框并接收
        document.addEventListener('dragover', function (event) {
            if (event.dataTransfer
                    && Array.prototype.indexOf.call(event.dataTransfer.types || [], 'Files') >= 0) {
                event.preventDefault();
            }
        });
        document.addEventListener('drop', function (event) {
            if (dropzone && dropzone.contains(event.target)) {
                return;
            }
            event.preventDefault();
            if (event.dataTransfer && event.dataTransfer.files && event.dataTransfer.files.length) {
                addFiles(event.dataTransfer.files, false);
            }
        });

        // 剪贴板上传：截图 / 从文件管理器复制的文件
        document.addEventListener('paste', function (event) {
            if (!event.clipboardData) {
                return;
            }
            var files = event.clipboardData.files;
            if (files && files.length) {
                event.preventDefault();
                addFiles(files, true);
                return;
            }
            var items = event.clipboardData.items || [];
            var fromItems = [];
            for (var i = 0; i < items.length; i++) {
                if (items[i].kind === 'file') {
                    var file = items[i].getAsFile();
                    if (file) {
                        fromItems.push(file);
                    }
                }
            }
            if (fromItems.length) {
                event.preventDefault();
                addFiles(fromItems, true);
            }
        });
    }

    if (mkdirForm) {
        bindBackdrop(mkdirDialog);

        if (mkdirOpenButton) {
            mkdirOpenButton.addEventListener('click', function () {
                openDialog(mkdirDialog);
                if (mkdirInput) {
                    window.setTimeout(function () {
                        mkdirInput.focus();
                    }, 0);
                }
            });
        }

        if (mkdirCancel) {
            mkdirCancel.addEventListener('click', function () {
                closeDialog(mkdirDialog);
            });
        }

        mkdirForm.addEventListener('submit', function (event) {
            event.preventDefault();
            if (creating) {
                return;
            }
            var name = mkdirInput ? mkdirInput.value.trim() : '';
            if (!name) {
                show(mkdirMessage, '请输入目录名', false);
                if (mkdirInput) {
                    mkdirInput.focus();
                }
                return;
            }
            if (name.length > 1024) {
                show(mkdirMessage, '目录名太长（不超过 1024 个字符）', false);
                return;
            }
            var body = new URLSearchParams();
            body.append('action', 'mkdir');
            body.append('name', name);
            creating = true;
            if (mkdirSubmit) {
                mkdirSubmit.disabled = true;
                mkdirSubmit.textContent = '创建中…';
            }
            clearMessage(mkdirMessage);
            postForm(body).then(function () {
                window.location.reload();
            }).catch(function (error) {
                creating = false;
                if (mkdirSubmit) {
                    mkdirSubmit.disabled = false;
                    mkdirSubmit.textContent = '创建';
                }
                show(mkdirMessage, error.message, false);
            });
        });
    }

    renderQueue();
})();
