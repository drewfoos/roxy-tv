// A stand-in for the NDK's <android/log.h>, for wrapper-check.cpp: the wrapper's log lines go
// to standard output.
#pragma once
#include <cstdarg>
#include <cstdio>
enum { ANDROID_LOG_VERBOSE = 2, ANDROID_LOG_ERROR = 6 };
static inline int __android_log_print(int prio, const char *tag, const char *fmt, ...)
{
    if (prio < ANDROID_LOG_ERROR)
        return 0;
    va_list va;
    va_start(va, fmt);
    printf("    [%s] ", tag);
    vprintf(fmt, va);
    printf("\n");
    va_end(va);
    return 0;
}
