package com.rheinmetal.tianshu.model;

import org.apache.http.Header;
import org.apache.http.HttpEntity;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.protocol.HttpClientContext;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.apache.http.config.SocketConfig;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;

/** A cancellable GET. Sequential requests in a repository batch borrow the same transport. */
final class ModelDownloadResponse implements Closeable {
    static final class Transport implements Closeable {
        private final PoolingHttpClientConnectionManager connections = new PoolingHttpClientConnectionManager();
        private final CloseableHttpClient client = HttpClients.custom().useSystemProperties()
                .setConnectionManager(connections).disableAutomaticRetries().disableContentCompression()
                .disableRedirectHandling().disableCookieManagement().setUserAgent("Tianshu-Model-Downloader/1.0").build();

        @Override
        public void close() throws IOException {
            client.close();
        }
    }

    private final HttpGet request;
    private final Transport transport;
    private final boolean ownsTransport;
    private CloseableHttpResponse response;

    ModelDownloadResponse(URI uri, int connectTimeout, int headerTimeout, Transport batch) {
        request = new HttpGet(uri);
        request.setConfig(RequestConfig.custom().setConnectTimeout(connectTimeout)
                .setSocketTimeout(headerTimeout).setNormalizeUri(false).build());
        ownsTransport = batch == null;
        transport = ownsTransport ? new Transport() : batch;
        // Covers TLS setup on a fresh socket. The per-request config also sets it on reused sockets.
        transport.connections.setDefaultSocketConfig(SocketConfig.custom().setSoTimeout(headerTimeout).build());
    }

    void resume(long offset, String validator) {
        request.setHeader("Range", "bytes=" + offset + "-");
        request.setHeader("If-Range", validator);
    }

    void start(int bodyTimeout) throws IOException {
        var context = HttpClientContext.create();
        response = transport.client.execute(request, context);
        if (response.getEntity() != null && response.getEntity().isStreaming()) {
            context.getConnection().setSocketTimeout(bodyTimeout);
        }
    }

    int status() {
        return response.getStatusLine().getStatusCode();
    }

    String header(String name) {
        Header value = response.getFirstHeader(name);
        return value == null ? null : value.getValue();
    }

    long contentLength() {
        HttpEntity entity = response.getEntity();
        return entity == null ? 0L : entity.getContentLength();
    }

    InputStream body() throws IOException {
        HttpEntity entity = response.getEntity();
        return entity == null ? InputStream.nullInputStream() : entity.getContent();
    }

    void abort() {
        request.abort();
    }

    @Override
    public void close() throws IOException {
        try {
            if (response != null) {
                response.close();
            }
        } finally {
            if (ownsTransport) {
                transport.close();
            }
        }
    }
}
