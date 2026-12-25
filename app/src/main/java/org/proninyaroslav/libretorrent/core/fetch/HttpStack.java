/*
 * Copyright (C) 2026 ZeroTor contributors
 *
 * This file is part of ZeroTor, a fork of LibreTorrent.
 *
 * ZeroTor is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.core.fetch;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.dnsoverhttps.DnsOverHttps;

/** Opens HTTP responses and decides per host whether the shield is needed. */
public class HttpStack {
    /** How to reach a host, in the order in which AUTO tries it. */
    private enum Route { DIRECT, RECORD, SEGMENT }

    private static final int MAX_ROUTE_FAILURES = 4;

    private final FetchConfig config;
    private final OkHttpClient direct;
    private final Dns secureDns;
    private OkHttpClient byRecord;
    private OkHttpClient bySegment;

    /** The route that last worked for a host. */
    private final Map<String, Route> routes = new ConcurrentHashMap<>();
    private final Map<String, Integer> failures = new ConcurrentHashMap<>();

    public HttpStack(FetchConfig config) {
        this(config, new OkHttpClient());
    }

    /** @param base supplies the TLS settings */
    HttpStack(FetchConfig config, OkHttpClient base) {
        this(config, base, Dns.SYSTEM, null);
    }

    HttpStack(FetchConfig config, OkHttpClient base, Dns systemDns, Dns secureDnsOverride) {
        this.config = config;
        direct = base.newBuilder()
                // With HTTP/2 all requests would share one TCP connection, and so one speed limit
                .protocols(Collections.singletonList(Protocol.HTTP_1_1))
                .connectionPool(new ConnectionPool(128, 30, TimeUnit.SECONDS))
                .connectTimeout(config.connectTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(config.readTimeoutMs, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(true)
                .dns(new SpreadDns(systemDns))
                .addNetworkInterceptor(HttpStack::keepSecrets)
                .build();
        secureDns = secureDnsOverride != null ? secureDnsOverride : new SpreadDns(
                doh("https://1.1.1.1/dns-query"),
                doh("https://8.8.8.8/dns-query"),
                Dns.SYSTEM
        );
    }

    /** Cookies are for the site they were given to, and not for where it redirects to. */
    private static Response keepSecrets(Interceptor.Chain chain) throws IOException {
        var request = chain.request();
        var from = chain.call().request().url();
        var to = request.url();
        if (request.header("Cookie") != null && (!site(from).equals(site(to)) || from.isHttps() && !to.isHttps())) {
            request = request.newBuilder().removeHeader("Cookie").build();
        }
        return chain.proceed(request);
    }

    private static String site(HttpUrl url) {
        var domain = url.topPrivateDomain();
        return domain == null ? url.host() : domain;
    }

    private Dns doh(String url) {
        // Addressed by IP: no plain-text lookup and no server name in the handshake
        return new DnsOverHttps.Builder()
                .client(new OkHttpClient.Builder()
                        .connectTimeout(4, TimeUnit.SECONDS)
                        .callTimeout(6, TimeUnit.SECONDS)
                        .build())
                .url(HttpUrl.get(url))
                .resolvePrivateAddresses(true)
                .build();
    }

    private synchronized OkHttpClient client(Route route) throws IOException {
        if (route == Route.DIRECT) {
            return direct;
        }
        if (byRecord == null) {
            var relay = new ShieldRelay(secureDns, config.connectTimeoutMs);
            byRecord = shielded(relay, ShieldRelay.MODE_RECORD);
            bySegment = shielded(relay, ShieldRelay.MODE_SEGMENT);
        }
        return route == Route.RECORD ? byRecord : bySegment;
    }

    private OkHttpClient shielded(ShieldRelay relay, String mode) {
        var proxies = List.of(new Proxy(Proxy.Type.HTTP, relay.address()));
        return direct.newBuilder()
                .connectionPool(new ConnectionPool(128, 30, TimeUnit.SECONDS))
                .dns(secureDns)
                .proxySelector(new ProxySelector() {
                    @Override
                    public List<Proxy> select(URI uri) {
                        return "https".equals(uri.getScheme()) ? proxies : List.of(Proxy.NO_PROXY);
                    }

                    @Override
                    public void connectFailed(URI uri, SocketAddress sa, IOException e) {
                    }
                })
                .proxyAuthenticator((route, response) ->
                        response.request().header("Proxy-Authorization") != null ? null :
                                response.request().newBuilder()
                                        .header("Proxy-Authorization", relay.credentials(mode))
                                        .build())
                .build();
    }

    static boolean isLocal(String host) {
        return host.equals("localhost") || host.equals("::1") || host.startsWith("127.")
                || host.startsWith("192.168.") || host.startsWith("10.");
    }

    /**
     * Executes the request, falling back to the shield if it is allowed and the host
     * can't be reached directly.
     *
     * @param onCall receives every call before it starts, so that the caller can cancel it
     */
    public Response open(Request request, Consumer<Call> onCall) throws IOException {
        var host = request.url().host();
        var shield = isLocal(host) ? FetchConfig.Shield.OFF : config.shield;
        if (shield == FetchConfig.Shield.OFF) {
            return execute(Route.DIRECT, request, onCall);
        }

        var known = routes.get(host);
        if (known != null && !(shield == FetchConfig.Shield.ALWAYS && known == Route.DIRECT)) {
            try {
                var response = execute(known, request, onCall);
                failures.remove(host);
                return response;
            } catch (CancelledException e) {
                throw e;
            } catch (IOException e) {
                // A single dropped connection says nothing about the route
                if (failures.merge(host, 1, Integer::sum) >= MAX_ROUTE_FAILURES) {
                    failures.remove(host);
                    routes.remove(host, known);
                }
                throw e;
            }
        }

        IOException error = null;
        for (var route : Route.values()) {
            if (route == Route.DIRECT && shield == FetchConfig.Shield.ALWAYS) {
                continue;
            }
            if (route == Route.SEGMENT && !request.isHttps()) {
                // Without TLS there is no handshake to split; RECORD already covers the encrypted DNS
                continue;
            }
            try {
                var response = execute(route, request, onCall);
                routes.put(host, route);
                return response;
            } catch (CancelledException e) {
                throw e;
            } catch (IOException e) {
                if (error == null) {
                    error = e;
                }
            }
        }
        throw error;
    }

    private Response execute(Route route, Request request, Consumer<Call> onCall) throws IOException {
        var call = client(route).newCall(request);
        onCall.accept(call);
        try {
            return call.execute();
        } catch (IOException e) {
            if (call.isCanceled()) {
                throw new CancelledException(e);
            }
            throw e;
        }
    }

    /** @return whether the shield was needed to reach the host */
    public boolean isShielded(String host) {
        var route = routes.get(host);
        return route != null && route != Route.DIRECT;
    }

    /** Forgets what is known about the network. Call it when the network changes. */
    public void onNetworkChanged() {
        routes.clear();
        ((SpreadDns) direct.dns()).clear();
        if (secureDns instanceof SpreadDns dns) {
            dns.clear();
        }
        direct.connectionPool().evictAll();
    }

    static final Set<String> MANAGED_HEADERS = Set.of(
            "range", "accept-encoding", "host", "connection", "content-length",
            "transfer-encoding", "if-range", "if-none-match", "if-modified-since");

    static class CancelledException extends IOException {
        CancelledException(Throwable cause) {
            super("Cancelled", cause);
        }
    }
}
