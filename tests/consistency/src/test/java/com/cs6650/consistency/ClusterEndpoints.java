package com.cs6650.consistency;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
/** Address fixture for future *IT cases. Never connects during default verify. */
public final class ClusterEndpoints {
    private ClusterEndpoints() {}
    public static List<URI> read(String variable, String defaults) {
        List<URI> nodes = Arrays.stream(System.getenv().getOrDefault(variable, defaults).split(","))
            .map(String::trim).map(URI::create).toList();
        if (nodes.size() != 5 || nodes.stream().distinct().count() != 5)
            throw new IllegalArgumentException(variable + " must contain exactly five distinct origins");
        for (URI uri : nodes) {
            if (!List.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !(uri.getPath().isEmpty() || uri.getPath().equals("/")))
                throw new IllegalArgumentException(variable + " must contain HTTP origins");
        }
        return nodes;
    }
}
