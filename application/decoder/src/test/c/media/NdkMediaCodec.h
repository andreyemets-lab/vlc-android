// SPDX-License-Identifier: GPL-2.0-or-later
// The part of the Android headers used by decoder.c, to test it on a computer
#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <sys/types.h>

typedef struct AMediaCodec AMediaCodec;
typedef struct AMediaFormat AMediaFormat;
typedef struct AMediaCrypto AMediaCrypto;
typedef struct ANativeWindow ANativeWindow;
typedef struct { int32_t offset, size; int64_t presentationTimeUs; uint32_t flags; } AMediaCodecBufferInfo;
typedef enum { AMEDIA_OK = 0, AMEDIA_ERROR_UNKNOWN = -10000 } media_status_t;
enum { AMEDIACODEC_INFO_TRY_AGAIN_LATER = -1 };
