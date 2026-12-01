package com.campus.plug;

import android.content.Context;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Android 4.4 的 TLS 补丁。
 *
 * 两个坑：
 *  1) 4.4 的 SSLSocket 默认只启用 TLSv1.0，而 broker.emqx.io / ntfy.sh 都要求 TLS1.2，
 *     握手直接回 "tlsv1 alert protocol version"。这里在建立连接后手动把 1.2 打开。
 *  2) 4.4 内置根证书是 2014 年的，没有 Let's Encrypt 的 ISRG Root X1（ntfy.sh 用它签），
 *     校验必然失败。这里把几个必要的根证书打进 assets，做成「系统信任库 + 内置根」的
 *     组合校验：先按系统规则验，系统不认再查内置根。
 */
public final class Tls {

    private static final String[] CERTS = {
            "certs/isrgrootx1.pem",
            "certs/isrg-root-x2.pem",
            "certs/digicert-global-root-g2.pem",
    };

    private static SSLContext context;
    private static SSLSocketFactory factory;

    private Tls() { }

    public static synchronized void init(Context c) {
        if (factory != null) return;
        try {
            X509TrustManager system = systemTrust();
            X509TrustManager extra = extraTrust(c);
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(null, new TrustManager[]{new Composite(system, extra)}, null);
            context = sc;
            factory = new Tuned(sc.getSocketFactory());
        } catch (Throwable t) {
            CrashLog.note(c, t);
        }
    }

    public static SSLSocketFactory socketFactory() {
        if (factory != null) return factory;
        try { return (SSLSocketFactory) SSLSocketFactory.getDefault(); } catch (Throwable t) { return null; }
    }

    public static SSLContext sslContext() {
        if (context != null) return context;
        try { return SSLContext.getDefault(); } catch (Throwable t) { return null; }
    }

    /** 4.4 上显式启用 TLS1.2（默认只开 TLS1.0） */
    static void tune(Socket s) {
        if (!(s instanceof SSLSocket)) return;
        SSLSocket ss = (SSLSocket) s;
        try {
            List<String> want = new ArrayList<String>();
            List<String> supported = new ArrayList<String>();
            for (String p : ss.getSupportedProtocols()) supported.add(p);
            for (String p : new String[]{"TLSv1.2", "TLSv1.1", "TLSv1"}) {
                if (supported.contains(p)) want.add(p);
            }
            if (!want.isEmpty()) ss.setEnabledProtocols(want.toArray(new String[0]));
        } catch (Throwable ignored) { }
    }

    private static X509TrustManager systemTrust() throws Exception {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(
                TrustManagerFactory.getDefaultAlgorithm());
        tmf.init((KeyStore) null);
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager) return (X509TrustManager) tm;
        }
        return null;
    }

    private static X509TrustManager extraTrust(Context c) {
        try {
            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            int n = 0;
            for (String name : CERTS) {
                InputStream in = null;
                try {
                    in = c.getAssets().open(name);
                    for (Certificate cert : cf.generateCertificates(in)) {
                        ks.setCertificateEntry("root" + (n++), cert);
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (in != null) try { in.close(); } catch (Throwable ignored) { }
                }
            }
            if (n == 0) return null;
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(
                    TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ks);
            for (TrustManager tm : tmf.getTrustManagers()) {
                if (tm instanceof X509TrustManager) return (X509TrustManager) tm;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /** 系统信任库优先，不认再查内置根证书 */
    private static final class Composite implements X509TrustManager {
        private final X509TrustManager a, b;

        Composite(X509TrustManager a, X509TrustManager b) {
            this.a = a;
            this.b = b;
        }

        @Override
        public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType)
                throws java.security.cert.CertificateException {
            if (a != null) { a.checkClientTrusted(chain, authType); return; }
            if (b != null) { b.checkClientTrusted(chain, authType); return; }
            throw new java.security.cert.CertificateException("no trust manager");
        }

        @Override
        public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType)
                throws java.security.cert.CertificateException {
            java.security.cert.CertificateException first = null;
            if (a != null) {
                try { a.checkServerTrusted(chain, authType); return; }
                catch (java.security.cert.CertificateException e) { first = e; }
            }
            if (b != null) { b.checkServerTrusted(chain, authType); return; }
            throw first != null ? first : new java.security.cert.CertificateException("untrusted");
        }

        @Override
        public java.security.cert.X509Certificate[] getAcceptedIssuers() {
            List<java.security.cert.X509Certificate> all =
                    new ArrayList<java.security.cert.X509Certificate>();
            if (a != null) {
                java.security.cert.X509Certificate[] x = a.getAcceptedIssuers();
                if (x != null) for (java.security.cert.X509Certificate c2 : x) all.add(c2);
            }
            if (b != null) {
                java.security.cert.X509Certificate[] x = b.getAcceptedIssuers();
                if (x != null) for (java.security.cert.X509Certificate c2 : x) all.add(c2);
            }
            return all.toArray(new java.security.cert.X509Certificate[0]);
        }
    }

    /** 建连后自动把 TLS1.2 打开 */
    private static final class Tuned extends SSLSocketFactory {
        private final SSLSocketFactory d;

        Tuned(SSLSocketFactory d) { this.d = d; }

        @Override public String[] getDefaultCipherSuites() { return d.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return d.getSupportedCipherSuites(); }

        @Override public Socket createSocket() throws java.io.IOException {
            Socket s = d.createSocket();
            tune(s);
            return s;
        }

        @Override public Socket createSocket(Socket s, String host, int port, boolean autoClose)
                throws java.io.IOException {
            Socket out = d.createSocket(s, host, port, autoClose);
            tune(out);
            return out;
        }

        @Override public Socket createSocket(String host, int port)
                throws java.io.IOException {
            Socket s = d.createSocket(host, port);
            tune(s);
            return s;
        }

        @Override public Socket createSocket(String host, int port, InetAddress localHost,
                                             int localPort) throws java.io.IOException {
            Socket s = d.createSocket(host, port, localHost, localPort);
            tune(s);
            return s;
        }

        @Override public Socket createSocket(InetAddress host, int port)
                throws java.io.IOException {
            Socket s = d.createSocket(host, port);
            tune(s);
            return s;
        }

        @Override public Socket createSocket(InetAddress address, int port,
                                             InetAddress localAddress, int localPort)
                throws java.io.IOException {
            Socket s = d.createSocket(address, port, localAddress, localPort);
            tune(s);
            return s;
        }
    }
}
