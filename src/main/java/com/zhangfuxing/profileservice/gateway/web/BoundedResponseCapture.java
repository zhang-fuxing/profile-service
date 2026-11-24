package com.zhangfuxing.profileservice.gateway.web;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * 边写边抓取的响应包装：内容照常写给客户端，同时把响应体留在内存里用于请求录制。
 * {@code maxBytes <= 0} 表示不设上限（完整录制/落盘模式）；否则只保留前 N 字节。
 */
public class BoundedResponseCapture extends HttpServletResponseWrapper {

    private final int maxBytes;

    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();

    private ServletOutputStream stream;

    private PrintWriter writer;

    private int totalBytes;

    public BoundedResponseCapture(HttpServletResponse response, int maxBytes) {
        super(response);
        this.maxBytes = maxBytes;
    }

    @Override
    public ServletOutputStream getOutputStream() throws IOException {
        if (stream == null) {
            ServletOutputStream target = ((HttpServletResponse) getResponse()).getOutputStream();
            stream = new ServletOutputStream() {
                @Override
                public void write(int b) throws IOException {
                    target.write(b);
                    capture(new byte[]{(byte) b}, 0, 1);
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    target.write(b, off, len);
                    capture(b, off, len);
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setWriteListener(WriteListener writeListener) {
                }
            };
        }
        return stream;
    }

    @Override
    public PrintWriter getWriter() throws IOException {
        if (writer == null) {
            Charset charset = charset();
            writer = new PrintWriter(new OutputStreamWriter(getOutputStream(), charset));
        }
        return writer;
    }

    public String bodyText() {
        if (writer != null) {
            writer.flush();
        }
        return new String(captured.toByteArray(), charset());
    }

    public int capturedBytes() {
        return totalBytes;
    }

    private Charset charset() {
        String encoding = getCharacterEncoding();
        try {
            return encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
        } catch (Exception ex) {
            return StandardCharsets.UTF_8;
        }
    }

    private void capture(byte[] bytes, int offset, int length) {
        totalBytes += length;
        if (maxBytes > 0 && captured.size() >= maxBytes) {
            return;
        }
        int remaining = maxBytes > 0 ? maxBytes - captured.size() : length;
        captured.write(bytes, offset, Math.min(length, remaining));
    }
}
