package com.xrdesk;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;

import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.IntPredicate;

/** Finds only an ADB daemon advertised by this phone. */
final class LocalAdbDiscovery implements NsdManager.DiscoveryListener {
    private final NsdManager manager;
    private final Set<InetAddress> addresses = new HashSet<>();
    private final ArrayDeque<NsdServiceInfo> pending = new ArrayDeque<>();
    private final Set<Integer> seenPorts = new HashSet<>();
    private final LinkedBlockingQueue<Integer> ports = new LinkedBlockingQueue<>();
    private boolean resolving;
    private volatile boolean stopped;

    private LocalAdbDiscovery(Context context) throws IOException {
        manager = context.getSystemService(NsdManager.class);
        for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            addresses.addAll(Collections.list(network.getInetAddresses()));
        }
    }

    static int find(Context context, String type) throws IOException, InterruptedException {
        return find(context, type, null);
    }

    static int find(Context context, String type, IntPredicate accept)
            throws IOException, InterruptedException {
        LocalAdbDiscovery discovery = new LocalAdbDiscovery(context);
        discovery.manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, discovery);
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (true) {
                Integer port = discovery.ports.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (port == null || port == 0) return 0;
                if (accept == null || accept.test(port)) return port;
            }
        } finally {
            discovery.stopped = true;
            try {
                discovery.manager.stopServiceDiscovery(discovery);
            } catch (IllegalArgumentException ignored) {
                // Discovery may already have stopped after a start error.
            }
        }
    }

    @Override
    public synchronized void onServiceFound(NsdServiceInfo service) {
        if (stopped) return;
        pending.add(service);
        resolveNext();
    }

    private void resolveNext() {
        if (resolving || pending.isEmpty() || stopped) return;
        resolving = true;
        // Discovery still owns its listener while each service is being resolved.
        manager.resolveService(pending.removeFirst(), new NsdManager.ResolveListener() {
            @Override public void onServiceResolved(NsdServiceInfo service) {
                finishResolution(service);
            }

            @Override public void onResolveFailed(NsdServiceInfo service, int error) {
                finishResolution(null);
            }
        });
    }

    private synchronized void finishResolution(NsdServiceInfo service) {
        resolving = false;
        if (stopped) return;
        if (service != null && addresses.contains(service.getHost()) && service.getPort() > 0
                && seenPorts.add(service.getPort())) {
            ports.offer(service.getPort());
        }
        resolveNext();
    }

    @Override public void onStartDiscoveryFailed(String type, int error) { ports.offer(0); }
    @Override public void onStopDiscoveryFailed(String type, int error) {}
    @Override public void onDiscoveryStarted(String type) {}
    @Override public void onDiscoveryStopped(String type) {}
    @Override public void onServiceLost(NsdServiceInfo service) {}
}
