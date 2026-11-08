/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.client.api;

import java.util.List;
import java.util.Optional;

/**
 * What the engine reports about its build and its cluster (<code>GET /system/status</code>).
 *
 * @param version The version the engine was built as. A build of the engine's <code>main</code>
 *            reports the last release's version, so the commit is what tells two builds apart.
 * @param commit The commit the engine was built from, shortened by the engine
 * @param nodes The ids of the cluster's nodes, sorted
 * @param features The features every node of the cluster carries, in the order the engine lists
 *            them; empty where the engine lists no features at all, as an engine older than the
 *            list answers
 */
public record EngineStatus(
    String version,
    String commit,
    List<String> nodes,
    Optional<List<String>> features
) {

    /**
     * Copies the node ids and the features, so the record stays as it was read.
     */
    public EngineStatus {
        nodes = List.copyOf(nodes);
        features = features.map(List::copyOf);
    }

}
