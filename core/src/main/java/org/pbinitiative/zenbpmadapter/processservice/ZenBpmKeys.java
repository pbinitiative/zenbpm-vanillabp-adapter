/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.processservice;

import java.util.OptionalLong;

/**
 * What an id the application or the platform hands over says about the engine: whether it is a key
 * the engine hands out at all. A key of a partition the engine does not have needs nothing of its
 * own: the engine answers it as it answers any key it does not know, see decision 69 in the
 * repository's DECISIONS.md.
 */
final class ZenBpmKeys {

    private ZenBpmKeys() {
    }

    /**
     * The key an id names. Every key the engine hands out is a positive number, so anything else
     * is the id of another BPMS.
     *
     * @param id The id
     * @return The key, empty where the id is no key of this engine
     */
    static OptionalLong keyOf(final String id) {
        if (id == null) {
            return OptionalLong.empty();
        }
        try {
            final var key = Long.parseLong(id);
            return key > 0 ? OptionalLong.of(key) : OptionalLong.empty();
        } catch (final NumberFormatException notANumber) {
            return OptionalLong.empty();
        }
    }

}
