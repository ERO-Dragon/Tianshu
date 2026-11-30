package com.rheinmetal.tianshu.model;

import org.apache.http.Header;
import org.apache.http.HttpEntity;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.protocol.HttpClientContext;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.BasicHttpClientConnectionManager;
import org.apache.http.config.SocketConfig;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;

/** One cancellable GET. Each active transfer owns its socket, including across the header/body timeout change. */
final class ModelDownloadResponse implements Closeable {
    private final HttpGet request;
    private final CloseableHttpClient client;
    private CloseableHttpResponse response;

    ModelDownloadResponse(URI uri, int connectTimeout, int headerTimeout) {
        request = new HttpGet(uri);
        request.setConfig(RequestConfig.custom().setConnectTimeout(connectTimeout)
                .setSocketTimeout(headerTimeout).setNormalizeUri(false).build());
        var connections = new BasicHttpClientConnectionManager();
        connections.setSocketConfig(SocketConfig.custom().setSoTimeout(headerTimeout).build());
        client = HttpClients.custom().useSystemProperties().setConnectionManager(connections)
                .disableAutomaticRetries().disableContentCompression().disableRedirectHandling()
                .disableCookieManagement().setUserAgent("Tianshu-Model-Downloader/1.0").build();
    }

    void resume(long offset, String validator) {
        request.setHeader("Range", "bytes=" + offset + "-");
        request.setHeader("If-Range", validator);
    }

    void start(int bodyTimeout) throws IOException {
        var context = HttpClientContext.create();
        response = client.execute(request, context);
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
            client.close();
        }
    }
}
