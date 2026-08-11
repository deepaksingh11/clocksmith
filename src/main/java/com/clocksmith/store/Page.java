package com.clocksmith.store;

import java.util.List;

/** A keyset page: the items, and the cursor to pass for the next page (null if this was the last). */
public record Page<T>(List<T> items, String nextCursor) {
}
