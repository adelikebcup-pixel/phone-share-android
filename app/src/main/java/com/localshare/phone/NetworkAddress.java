package com.localshare.phone;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class NetworkAddress {
    public static List<String> addresses() {
        List<String> wifi = new ArrayList<>(), other = new ArrayList<>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName().toLowerCase(java.util.Locale.ROOT);
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun")) continue;
                for (InetAddress address : Collections.list(nif.getInetAddresses())) {
                    if (!(address instanceof Inet4Address) || address.isLoopbackAddress() || address.isLinkLocalAddress()) continue;
                    if (name.contains("wlan") || name.contains("wifi") || name.contains("ap")) wifi.add(address.getHostAddress());
                    else if (address.isSiteLocalAddress()) other.add(address.getHostAddress());
                }
            }
        } catch (Exception ignored) {}
        wifi.addAll(other);
        return wifi;
    }
    public static String primaryUrl(int port) {
        List<String> ips = addresses();
        return ips.isEmpty() ? "" : "http://" + ips.get(0) + ":" + port;
    }
}
