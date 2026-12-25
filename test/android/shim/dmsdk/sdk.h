// What platform_android.cpp needs from the engine, for a JVM on the host
#pragma once

#include <jni.h>
#include <stdint.h>
#include <stdio.h>

#define dmLogError(...) (fprintf(stderr, "  engine: " __VA_ARGS__), fprintf(stderr, "\n"))
