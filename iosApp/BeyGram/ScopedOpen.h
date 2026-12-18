#pragma once
#include <fcntl.h>
// Darwin's variadic openat is unavailable to Swift. This non-creating wrapper never takes a mode.
static inline int bg_open_entry(int parent, const char *entry, int flags) {
    return openat(parent, entry, flags);
}
