package dev.leafskins;

import static dev.leafskins.Failure.require;

import java.net.*;
import java.util.*;

final class UrlPolicy {
    static String domain(String s) {
        require(
                s.length() <= 253
                        && s.matches("([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?[.])+[a-z]{2,63}"));
        return s;
    }

    static URI parse(String s, Set<String> hosts) {
        require(s.length() <= 1024 && s.matches("https://[a-z0-9.-]+/[a-zA-Z0-9_./-]+[.]png"));
        URI u = URI.create(s);
        require(
                u.getHost() != null
                        && hosts.contains(domain(u.getHost()))
                        && !s.contains("..")
                        && u.normalize().equals(u));
        return u;
    }

    // Called by the HTTP connection manager for each new socket. Reject mixed answer sets.
    static InetAddress[] checked(InetAddress[] answer) throws UnknownHostException {
        if (answer.length == 0 || answer.length > 32) throw new UnknownHostException();
        for (InetAddress address : answer) {
            byte[] bytes = address.getAddress();
            int a = bytes[0] & 255, b = bytes[1] & 255, c = bytes[2] & 255;
            if (address.isAnyLocalAddress()
                    || address.isLoopbackAddress()
                    || address.isLinkLocalAddress()
                    || address.isSiteLocalAddress()
                    || address.isMulticastAddress()) throw new UnknownHostException();
            if (bytes.length == 4) {
                if (a == 0
                        || a >= 224
                        || (a == 100 && b >= 64 && b <= 127)
                        || (a == 192 && (b == 0 || b == 88 && c == 99))
                        || (a == 198 && (b == 18 || b == 19 || b == 51 && c == 100))
                        || (a == 203 && b == 0 && c == 113)
                        || address.getHostAddress().equals("168.63.129.16"))
                    throw new UnknownHostException();
            } else if ((a & 0xe0) != 0x20
                    || a == 0x20
                            && (b == 2 || b == 1 && (c <= 1 || c == 13 && (bytes[3] & 255) == 184))
                    || a == 0x3f && (b & 0xf0) == 0xf0) throw new UnknownHostException();
        }
        return answer.clone();
    }
}
