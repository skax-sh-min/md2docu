package com.md2docu.controller;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

@Component
public class JsonRequestLimitFilter extends OncePerRequestFilter {
    private final long maxBytes;

    public JsonRequestLimitFilter(@Value("${app.http.max-json-bytes:2097152}") long maxBytes) {
        if (maxBytes <= 0) throw new IllegalArgumentException("app.http.max-json-bytes must be positive");
        this.maxBytes = maxBytes;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        String contentType = request.getContentType();
        return contentType == null || !contentType.toLowerCase().startsWith(MediaType.APPLICATION_JSON_VALUE)
            || !(path.startsWith("/api/convert/") || path.equals("/api/preview"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getContentLengthLong() > maxBytes) {
            reject(response);
            return;
        }
        try {
            chain.doFilter(new LimitedRequest(request, maxBytes), response);
        } catch (BodyTooLargeException exception) {
            if (!response.isCommitted()) reject(response);
        }
    }

    private void reject(HttpServletResponse response) throws IOException {
        response.resetBuffer();
        response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"JSON 요청 본문이 최대 허용량 " + maxBytes
            + "바이트를 초과했습니다.\"}");
    }

    private static final class LimitedRequest extends HttpServletRequestWrapper {
        private final long limit;
        private LimitedInputStream input;
        private BufferedReader reader;

        private LimitedRequest(HttpServletRequest request, long limit) {
            super(request);
            this.limit = limit;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (reader != null) throw new IllegalStateException("getReader has already been called");
            if (input == null) input = new LimitedInputStream(super.getInputStream(), limit);
            return input;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            if (input != null) throw new IllegalStateException("getInputStream has already been called");
            if (reader == null) {
                Charset charset = getCharacterEncoding() == null
                    ? StandardCharsets.UTF_8 : Charset.forName(getCharacterEncoding());
                input = new LimitedInputStream(super.getInputStream(), limit);
                reader = new BufferedReader(new InputStreamReader(input, charset));
            }
            return reader;
        }
    }

    private static final class LimitedInputStream extends ServletInputStream {
        private final ServletInputStream delegate;
        private final long limit;
        private long read;

        private LimitedInputStream(ServletInputStream delegate, long limit) {
            this.delegate = delegate;
            this.limit = limit;
        }

        @Override
        public int read() throws IOException {
            int value = delegate.read();
            if (value >= 0) count(1);
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            int count = delegate.read(bytes, offset, length);
            if (count > 0) count(count);
            return count;
        }

        @Override
        public long skip(long count) throws IOException {
            long skipped = delegate.skip(count);
            count(skipped);
            return skipped;
        }

        private void count(long value) {
            read += value;
            if (read > limit) throw new BodyTooLargeException(limit);
        }

        @Override public boolean isFinished() { return delegate.isFinished(); }
        @Override public boolean isReady() { return delegate.isReady(); }
        @Override public void setReadListener(ReadListener listener) { delegate.setReadListener(listener); }
        @Override public void close() throws IOException { delegate.close(); }
    }

    public static final class BodyTooLargeException extends RuntimeException {
        private final long limit;

        public BodyTooLargeException(long limit) {
            this.limit = limit;
        }

        public long limit() {
            return limit;
        }
    }
}
